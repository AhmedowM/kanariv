/**
 * @file test_engine_queue_lock.cpp
 * @brief The engine queue lock's fairness contract, in isolation from the engine.
 */

#include <atomic>
#include <catch2/catch_test_macros.hpp>
#include <chrono>
#include <engine/queue_lock.hpp>
#include <mutex>
#include <thread>
#include <vector>

using kanariv::engine::detail::QueueLock;
using namespace std::chrono_literals;

TEST_CASE("queue lock refuses bargers and re-entry", "[engine][queue_lock]") {
    QueueLock lk;
    REQUIRE(lk.try_lock());
    // Not recursive, and the fail-fast path never jumps the holder: the monitor
    // is meant to skip a tick, not to win against whoever is already in line.
    REQUIRE_FALSE(lk.try_lock());
    std::atomic<bool> queued_refused{false};
    std::thread contender([&lk, &queued_refused] { queued_refused.store(!lk.try_lock()); });
    contender.join();
    REQUIRE(queued_refused.load());
    lk.unlock();
    REQUIRE(lk.try_lock());
    lk.unlock();
}

TEST_CASE("queue lock hands off in arrival order", "[engine][queue_lock][race]") {
    QueueLock lk;
    std::mutex orderMtx;
    std::vector<int> order;
    // Held while the waiters arrive, so arrival order is the line's order.
    lk.lock();
    std::vector<std::thread> waiters;
    for (int i = 0; i < 3; ++i) {
        waiters.emplace_back([&lk, &order, &orderMtx, i] {
            if (!lk.try_lock_for(2s))
                return;
            std::this_thread::sleep_for(20ms);
            {
                std::lock_guard<std::mutex> guard{orderMtx};
                order.push_back(i);
            }
            lk.unlock();
        });
        std::this_thread::sleep_for(80ms);
    }
    lk.unlock();
    for (auto& waiter : waiters)
        waiter.join();
    REQUIRE(order == std::vector<int>{0, 1, 2});
}

TEST_CASE("a timed-out waiter leaves the line without stranding it", "[engine][queue_lock][race]") {
    QueueLock lk;
    std::atomic<bool> firstGot{false};
    std::atomic<bool> lateGot{true};
    lk.lock();
    std::thread first([&lk, &firstGot] {
        firstGot.store(lk.try_lock_for(2s));
        if (firstGot.load())
            lk.unlock();
    });
    std::this_thread::sleep_for(80ms);
    std::thread late([&lk, &lateGot] { lateGot.store(lk.try_lock_for(60ms)); });
    late.join();
    // The abandoned slot sits between the holder and `first`; if it stayed in
    // line it would become the front and `first` would never be served.
    REQUIRE_FALSE(lateGot.load());
    lk.unlock();
    first.join();
    REQUIRE(firstGot.load());
}

TEST_CASE("a hot loop cannot starve a bounded wait", "[engine][queue_lock][race]") {
    // The #243 shape: a seeker-style loop holding for a few ms back-to-back,
    // against control calls that each wait a bounded time. `std::timed_mutex`
    // lets the loop win every handoff, so the waits expire at 30 ms holds; the
    // front-of-line rule makes each one succeed at the next release.
    QueueLock lk;
    std::atomic<bool> run{true};
    std::atomic<int> bargerHolds{0};
    std::thread barger([&lk, &run, &bargerHolds] {
        while (run.load(std::memory_order_relaxed)) {
            if (lk.try_lock_for(2s)) {
                ++bargerHolds;
                std::this_thread::sleep_for(5ms);
                lk.unlock();
            }
        }
    });
    // Let the loop establish itself before anything waits, so the control calls
    // contend with a barger rather than with a thread that is still starting.
    for (int spin = 0; spin < 2000 && bargerHolds.load() < 3; ++spin)
        std::this_thread::sleep_for(1ms);
    int refused = 0;
    for (int i = 0; i < 50; ++i) {
        if (!lk.try_lock_for(500ms))
            ++refused;
        else
            std::this_thread::sleep_for(2ms);
        lk.unlock();
    }
    run.store(false, std::memory_order_relaxed);
    barger.join();
    // Without the barger ever yielding, a starvable lock makes all 50 fail.
    REQUIRE(bargerHolds.load() > 20);
    REQUIRE(refused == 0);
}

TEST_CASE("queue lock holds the lock exclusively under contention", "[engine][queue_lock][race]") {
    QueueLock lk;
    long guarded = 0;
    std::atomic<int> refused{0};
    std::vector<std::thread> threads;
    for (int t = 0; t < 4; ++t) {
        threads.emplace_back([&lk, &guarded, &refused] {
            for (int i = 0; i < 200; ++i) {
                if (!lk.try_lock_for(5s)) {
                    ++refused;
                    continue;
                }
                const long seen = guarded;
                std::this_thread::sleep_for(1ms);
                guarded = seen + 1;
                lk.unlock();
            }
        });
    }
    for (auto& thread : threads)
        thread.join();
    REQUIRE(refused.load() == 0);
    // Every increment read and wrote under the lock, so none were lost.
    REQUIRE(guarded == 800);
}
