module;
#include <kanariv/engine/engine.hpp>
#include <kanariv/engine/queue_manager.hpp>

export module kanariv.engine:core;

export namespace kanariv::engine {
using ::kanariv::engine::CurrentTrackView;
using ::kanariv::engine::Engine;
using ::kanariv::engine::EngineEventBus;
using ::kanariv::engine::QueueManager;
} // namespace kanariv::engine
