/**
 * @file queue_lock.hpp
 * @brief The engine's queue lock: a fair mutex with bounded acquisition.
 */

#pragma once

#include <chrono>
#include <condition_variable>
#include <deque>
#include <memory>
#include <mutex>

namespace kanariv::engine::detail {

/**
 * @brief A FIFO (fair) mutex for the engine's queue state.
 *
 * @details `std::timed_mutex` hands ownership to whichever thread wins the race
 * on release, so a thread that loops acquire/release can starve a waiter
 * however short each hold is. Measured on the red #243: a seek loop held the
 * queue lock for 30.6 ms at a time at essentially 100% duty, and a control call
 * lost all seventeen handoffs inside its 500 ms budget -- the refusals named the
 * holder, never a long hold. This lock makes the front of the line the owner, so
 * a bounded wait succeeds after at most (callers ahead) x (their hold).
 *
 * @par Ownership
 * One slot per caller in `line_`; the thread at the front owns the lock and is
 * the only one that pops. A caller that times out erases its own slot, and
 * never the front, so giving up cannot strand whoever is next.
 *
 * @par Contract
 * Not recursive -- re-entering from the owner blocks it against itself, as
 * `std::timed_mutex` did. `try_lock()` never barges: it fails whenever anyone is
 * already in line, which is what the monitor's fail-fast path wants (skip the
 * tick, retry on the next one) and is the whole point of the fairness.
 */
class QueueLock {
  public:
    QueueLock() = default;
    QueueLock(const QueueLock&) = delete;
    QueueLock& operator=(const QueueLock&) = delete;

    /// Waits until the caller is at the front of the line.
    void lock() {
        std::unique_lock<std::mutex> lk{mtx_};
        auto slot = std::make_shared<Slot>();
        line_.push_back(slot);
        cv_.wait(lk, [this, &slot] { return line_.front() == slot; });
    }

    /// Non-blocking; fails when the lock is held or anyone is already waiting.
    bool try_lock() noexcept {
        std::lock_guard<std::mutex> lk{mtx_};
        if (!line_.empty())
            return false;
        line_.push_back(std::make_shared<Slot>());
        return true;
    }

    /// Bounded acquisition; the wait covers everyone ahead, not a fixed budget.
    bool try_lock_for(std::chrono::milliseconds wait) {
        std::unique_lock<std::mutex> lk{mtx_};
        auto slot = std::make_shared<Slot>();
        line_.push_back(slot);
        if (line_.front() == slot)
            return true;
        if (cv_.wait_for(lk, wait, [this, &slot] { return line_.front() == slot; }))
            return true;
        // The predicate is re-checked before `wait_for` reports a timeout, so
        // this is either still queued (leave the line) or already owned (stay).
        if (line_.front() == slot)
            return true;
        std::erase(line_, slot);
        cv_.notify_all();
        return false;
    }

    /// Releases and wakes the line; the next front becomes the owner.
    void unlock() noexcept {
        {
            std::lock_guard<std::mutex> lk{mtx_};
            if (!line_.empty())
                line_.pop_front();
        }
        cv_.notify_all();
    }

  private:
    struct Slot {};

    std::mutex mtx_;
    std::condition_variable cv_;
    std::deque<std::shared_ptr<Slot>> line_;
};

} // namespace kanariv::engine::detail
