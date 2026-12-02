/**
 * @file queue_lock.hpp
 * @brief The engine's queue lock: a fair mutex with bounded acquisition.
 */

#pragma once

#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <vector>

namespace kanariv::engine::detail {

/**
 * @brief A FIFO (fair) mutex for the engine's queue state.
 *
 * @details Uses an uncontended fast path (zero heap allocations on `try_lock()`
 * and uncontended `lock()`/`try_lock_for()`) while preserving strict FIFO
 * fairness via ticket ordering when contended.
 */
class QueueLock {
  public:
    QueueLock() = default;
    QueueLock(const QueueLock&) = delete;
    QueueLock& operator=(const QueueLock&) = delete;

    /// Waits until the lock is free and the caller is at the front of the line.
    void lock() {
        std::unique_lock<std::mutex> lk{mtx_};
        if (!held_ && waiters_.empty()) {
            held_ = true;
            return;
        }
        const std::uint64_t ticket = nextTicket_++;
        waiters_.push_back(ticket);
        cv_.wait(lk, [this, ticket] { return !held_ && waiters_.front() == ticket; });
        waiters_.erase(waiters_.begin());
        held_ = true;
    }

    /// Non-blocking; fails when the lock is held or anyone is already waiting.
    bool try_lock() noexcept {
        std::lock_guard<std::mutex> lk{mtx_};
        if (held_ || !waiters_.empty())
            return false;
        held_ = true;
        return true;
    }

    /// Bounded acquisition; the wait covers everyone ahead, not a fixed budget.
    bool try_lock_for(std::chrono::milliseconds wait) {
        std::unique_lock<std::mutex> lk{mtx_};
        if (!held_ && waiters_.empty()) {
            held_ = true;
            return true;
        }
        const std::uint64_t ticket = nextTicket_++;
        waiters_.push_back(ticket);
        if (cv_.wait_for(lk, wait,
                         [this, ticket] { return !held_ && waiters_.front() == ticket; })) {
            waiters_.erase(waiters_.begin());
            held_ = true;
            return true;
        }
        std::erase(waiters_, ticket);
        cv_.notify_all();
        return false;
    }

    /// Releases and wakes the line; the next front becomes eligible.
    void unlock() noexcept {
        {
            std::lock_guard<std::mutex> lk{mtx_};
            held_ = false;
        }
        cv_.notify_all();
    }

  private:
    std::mutex mtx_;
    std::condition_variable cv_;
    bool held_{false};
    std::uint64_t nextTicket_{0};
    std::vector<std::uint64_t> waiters_;
};

} // namespace kanariv::engine::detail
