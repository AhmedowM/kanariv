#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <expected>
#include <kanariv/fwd.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <optional>
#include <span>
#include <unordered_set>
#include <vector>

/**
 * @file queue_next.hpp
 * @brief Pure entry-ID-based queue ordering, edit reconciliation, and navigation planner.
 * @ingroup kanariv_engine
 */

namespace kanariv::engine::detail {

/** @brief Returns the zero-based index of @p entryId in @p order, or nullopt. */
[[nodiscard]] inline std::optional<std::size_t> indexOfEntry(std::span<const std::int64_t> order,
                                                             std::int64_t entryId) noexcept {
    if (entryId == 0)
        return std::nullopt;
    for (std::size_t i = 0; i < order.size(); ++i) {
        if (order[i] == entryId)
            return i;
    }
    return std::nullopt;
}

/**
 * @brief Resolves the visible playback order of stable entry IDs.
 * @details When shuffle is disabled or `shuffle_perm` is empty, returns
 * `originalIds`. When shuffle is active with a permutation, keeps valid
 * entries from `shuffle_perm` in their permuted order (deduplicated) and
 * appends any entries from `originalIds` not yet in `shuffle_perm`.
 */
[[nodiscard]] inline std::vector<std::int64_t>
resolvePlaybackOrder(std::span<const std::int64_t> originalIds,
                     const kanariv::types::QueuePlaybackState& state) {
    if (!state.shuffle_enabled || state.shuffle_perm.empty()) {
        return {originalIds.begin(), originalIds.end()};
    }
    std::unordered_set<std::int64_t> valid(originalIds.begin(), originalIds.end());
    std::unordered_set<std::int64_t> seen;
    seen.reserve(originalIds.size());
    std::vector<std::int64_t> out;
    out.reserve(originalIds.size());
    for (std::int64_t eid : state.shuffle_perm) {
        if (valid.contains(eid) && seen.insert(eid).second)
            out.push_back(eid);
    }
    for (std::int64_t eid : originalIds) {
        if (seen.insert(eid).second)
            out.push_back(eid);
    }
    return out;
}

/**
 * @brief Computes the new QueuePlaybackState when enabling shuffle with @p mode.
 */
template <typename ShuffleFn>
[[nodiscard]] kanariv::types::QueuePlaybackState
planShuffleEnable(std::span<const std::int64_t> originalIds,
                  const kanariv::types::QueuePlaybackState& current,
                  kanariv::types::ShuffleMode mode, ShuffleFn&& shuffleSpan) {
    kanariv::types::QueuePlaybackState next = current;
    next.shuffle_enabled = true;
    if (mode == kanariv::types::ShuffleMode::NextCycle) {
        next.shuffle_pending_next_cycle = true;
        return next;
    }
    next.shuffle_pending_next_cycle = false;
    if (originalIds.empty()) {
        next.shuffle_perm.clear();
        return next;
    }
    if (mode == kanariv::types::ShuffleMode::All) {
        std::vector<std::int64_t> perm;
        perm.reserve(originalIds.size());
        const bool hasCur =
            current.current_entry_id != 0 && indexOfEntry(originalIds, current.current_entry_id);
        if (hasCur)
            perm.push_back(current.current_entry_id);
        for (std::int64_t eid : originalIds) {
            if (!hasCur || eid != current.current_entry_id)
                perm.push_back(eid);
        }
        const std::size_t shuffleStart = hasCur ? 1 : 0;
        if (perm.size() > shuffleStart + 1)
            shuffleSpan(
                std::span<std::int64_t>(perm.data() + shuffleStart, perm.size() - shuffleStart));
        next.shuffle_perm = std::move(perm);
        return next;
    }
    // ShuffleMode::Upcoming: keep current entry and already-played prefix fixed.
    std::vector<std::int64_t> order = resolvePlaybackOrder(originalIds, current);
    const auto curIdx = indexOfEntry(order, current.current_entry_id);
    const std::size_t shuffleStart = curIdx ? (*curIdx + 1) : 0;
    if (order.size() > shuffleStart + 1)
        shuffleSpan(
            std::span<std::int64_t>(order.data() + shuffleStart, order.size() - shuffleStart));
    next.shuffle_perm = std::move(order);
    return next;
}

/** @brief Computes the new QueuePlaybackState when disabling shuffle. */
[[nodiscard]] inline kanariv::types::QueuePlaybackState
planShuffleDisable(const kanariv::types::QueuePlaybackState& current) {
    kanariv::types::QueuePlaybackState next = current;
    next.shuffle_enabled = false;
    next.shuffle_pending_next_cycle = false;
    next.shuffle_perm.clear();
    return next;
}

struct InsertPlan {
    std::int64_t originalInsertIndex{-1}; ///< -1 = append, else [0, originalCount].
    bool updatePerm{false};
    std::size_t permInsertIndex{0};
};

[[nodiscard]] inline kanariv::utils::Expected<InsertPlan>
planInsertLocation(std::span<const std::int64_t> originalIds,
                   const kanariv::types::QueuePlaybackState& state,
                   kanariv::types::QueueInsertTarget target, std::optional<std::size_t> position) {
    InsertPlan plan;
    const bool shuffled = state.shuffle_enabled && !state.shuffle_perm.empty();
    if (!shuffled) {
        switch (target) {
        case kanariv::types::QueueInsertTarget::Append:
            plan.originalInsertIndex = -1;
            return plan;
        case kanariv::types::QueueInsertTarget::Next: {
            const auto cur = indexOfEntry(originalIds, state.current_entry_id);
            plan.originalInsertIndex = cur ? static_cast<std::int64_t>(*cur + 1) : 0;
            return plan;
        }
        case kanariv::types::QueueInsertTarget::AtPosition:
            if (!position || *position > originalIds.size())
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg, "queue insert position out of range")};
            plan.originalInsertIndex = static_cast<std::int64_t>(*position);
            return plan;
        }
    }
    // Shuffled: original order appends; playback permutation receives the new IDs at target.
    const auto order = resolvePlaybackOrder(originalIds, state);
    plan.originalInsertIndex = -1;
    plan.updatePerm = true;
    switch (target) {
    case kanariv::types::QueueInsertTarget::Append:
        plan.permInsertIndex = order.size();
        return plan;
    case kanariv::types::QueueInsertTarget::Next: {
        const auto cur = indexOfEntry(order, state.current_entry_id);
        plan.permInsertIndex = cur ? (*cur + 1) : 0;
        return plan;
    }
    case kanariv::types::QueueInsertTarget::AtPosition:
        if (!position || *position > order.size())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "queue insert position out of range")};
        plan.permInsertIndex = *position;
        return plan;
    }
    return plan;
}

[[nodiscard]] inline kanariv::types::QueuePlaybackState
applyInsertToState(std::span<const std::int64_t> originalIdsBefore,
                   const kanariv::types::QueuePlaybackState& state, const InsertPlan& plan,
                   std::span<const std::int64_t> newEntryIds) {
    kanariv::types::QueuePlaybackState next = state;
    if (plan.updatePerm) {
        auto perm = resolvePlaybackOrder(originalIdsBefore, state);
        const std::size_t idx = std::min(plan.permInsertIndex, perm.size());
        perm.insert(perm.begin() + static_cast<std::ptrdiff_t>(idx), newEntryIds.begin(),
                    newEntryIds.end());
        next.shuffle_perm = std::move(perm);
    }
    return next;
}

struct MovePlan {
    bool moveInOriginalOrder{true};
    std::size_t toOriginalIndex{0};
    kanariv::types::QueuePlaybackState nextState{};
};

[[nodiscard]] inline kanariv::utils::Expected<MovePlan>
planMove(std::span<const std::int64_t> originalIds, const kanariv::types::QueuePlaybackState& state,
         std::int64_t entryId, kanariv::types::QueueInsertTarget target,
         std::optional<std::size_t> position) {
    const auto origIdx = indexOfEntry(originalIds, entryId);
    if (!origIdx)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                         "queue entry not found")};
    MovePlan plan;
    plan.nextState = state;
    const bool shuffled = state.shuffle_enabled && !state.shuffle_perm.empty();
    if (shuffled) {
        plan.moveInOriginalOrder = false;
        auto perm = resolvePlaybackOrder(originalIds, state);
        const auto fromPerm = indexOfEntry(perm, entryId);
        if (!fromPerm)
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue entry not found")};
        perm.erase(perm.begin() + static_cast<std::ptrdiff_t>(*fromPerm));
        std::size_t dest = perm.size();
        switch (target) {
        case kanariv::types::QueueInsertTarget::Append:
            dest = perm.size();
            break;
        case kanariv::types::QueueInsertTarget::Next: {
            if (entryId == state.current_entry_id) {
                dest = *fromPerm;
            } else {
                const auto cur = indexOfEntry(perm, state.current_entry_id);
                dest = cur ? (*cur + 1) : 0;
            }
            break;
        }
        case kanariv::types::QueueInsertTarget::AtPosition:
            if (!position || *position > perm.size())
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg, "queue move index out of range")};
            dest = *position;
            break;
        }
        perm.insert(perm.begin() + static_cast<std::ptrdiff_t>(dest), entryId);
        plan.nextState.shuffle_perm = std::move(perm);
        return plan;
    }

    plan.moveInOriginalOrder = true;
    const std::size_t n = originalIds.size();
    switch (target) {
    case kanariv::types::QueueInsertTarget::Append:
        plan.toOriginalIndex = n - 1;
        return plan;
    case kanariv::types::QueueInsertTarget::Next: {
        if (entryId == state.current_entry_id) {
            plan.toOriginalIndex = *origIdx;
            return plan;
        }
        const auto cur = indexOfEntry(originalIds, state.current_entry_id);
        if (!cur) {
            plan.toOriginalIndex = 0;
            return plan;
        }
        std::size_t dest = *cur + 1;
        if (*origIdx < dest)
            --dest;
        if (dest >= n)
            dest = n - 1;
        plan.toOriginalIndex = dest;
        return plan;
    }
    case kanariv::types::QueueInsertTarget::AtPosition:
        if (!position || *position >= n)
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "queue move index out of range")};
        plan.toOriginalIndex = *position;
        return plan;
    }
    return plan;
}

struct EntryNavPlan {
    bool atEnd{false};
    std::int64_t entryId{0};
    kanariv::types::QueuePlaybackState nextState{};
};

template <typename ShuffleFn>
[[nodiscard]] kanariv::utils::Expected<EntryNavPlan>
planNextEntry(std::span<const std::int64_t> originalIds,
              const kanariv::types::QueuePlaybackState& current, bool stopAtEnd, bool detached,
              ShuffleFn&& shuffleSpan) {
    if (originalIds.empty())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "empty queue")};

    EntryNavPlan out;
    out.nextState = current;
    auto order = resolvePlaybackOrder(originalIds, current);

    if (detached) {
        if (current.current_entry_id != 0 && indexOfEntry(order, current.current_entry_id)) {
            out.entryId = current.current_entry_id;
            out.nextState.position_ms = 0;
            return out;
        }
    }

    if (!detached && current.repeat_mode == kanariv::types::RepeatMode::One &&
        current.current_entry_id != 0 && indexOfEntry(order, current.current_entry_id)) {
        out.entryId = current.current_entry_id;
        out.nextState.position_ms = 0;
        return out;
    }

    const auto curIdx = indexOfEntry(order, current.current_entry_id);
    if (!curIdx) {
        if (current.shuffle_pending_next_cycle ||
            (current.shuffle_enabled && current.shuffle_perm.empty())) {
            std::vector<std::int64_t> perm(originalIds.begin(), originalIds.end());
            if (perm.size() > 1)
                shuffleSpan(std::span<std::int64_t>(perm));
            out.nextState.shuffle_perm = perm;
            out.nextState.shuffle_pending_next_cycle = false;
            out.entryId = perm[0];
        } else {
            out.entryId = order[0];
        }
        out.nextState.current_entry_id = out.entryId;
        out.nextState.position_ms = 0;
        return out;
    }

    if (*curIdx + 1 < order.size()) {
        out.entryId = order[*curIdx + 1];
        out.nextState.current_entry_id = out.entryId;
        out.nextState.position_ms = 0;
        return out;
    }

    // End of cycle reached.
    if (stopAtEnd && current.repeat_mode == kanariv::types::RepeatMode::Off) {
        out.atEnd = true;
        out.nextState.current_entry_id = 0;
        out.nextState.position_ms = 0;
        if (current.shuffle_pending_next_cycle) {
            std::vector<std::int64_t> perm(originalIds.begin(), originalIds.end());
            if (perm.size() > 1)
                shuffleSpan(std::span<std::int64_t>(perm));
            out.nextState.shuffle_perm = std::move(perm);
            out.nextState.shuffle_pending_next_cycle = false;
        }
        return out;
    }

    // Wrap to start of next cycle (Repeat All, or manual next()).
    if (current.shuffle_pending_next_cycle ||
        (current.shuffle_enabled &&
         current.shuffle_cycle_policy == kanariv::types::ShuffleCyclePolicy::Reshuffle)) {
        std::vector<std::int64_t> perm(originalIds.begin(), originalIds.end());
        if (perm.size() > 1)
            shuffleSpan(std::span<std::int64_t>(perm));
        out.nextState.shuffle_perm = perm;
        out.nextState.shuffle_pending_next_cycle = false;
        out.entryId = perm[0];
    } else {
        out.entryId = order[0];
    }
    out.nextState.current_entry_id = out.entryId;
    out.nextState.position_ms = 0;
    return out;
}

[[nodiscard]] inline kanariv::utils::Expected<EntryNavPlan>
planPrevEntry(std::span<const std::int64_t> originalIds,
              const kanariv::types::QueuePlaybackState& current) {
    if (originalIds.empty())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "empty queue")};
    const auto order = resolvePlaybackOrder(originalIds, current);
    const auto curIdx = indexOfEntry(order, current.current_entry_id);
    if (!curIdx)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "at start")};
    EntryNavPlan out;
    out.nextState = current;
    out.entryId = (*curIdx == 0) ? order[0] : order[*curIdx - 1];
    out.nextState.current_entry_id = out.entryId;
    out.nextState.position_ms = 0;
    return out;
}

} // namespace kanariv::engine::detail
