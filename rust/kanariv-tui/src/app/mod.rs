//! Pure TUI state machine, actions, and side-effect descriptions.
//!
//! No terminal or network I/O lives in this module; [update] mutates
//! [`AppState`] deterministically and returns [`Effect`] values for the
//! runtime shell to execute.

mod actions;
mod state;
mod update;

pub use actions::{Action, Effect};
pub use state::{
    AppState, BuildInfo, CoverPayload, FocusPane, Modal, PaneId, SettingsCategory, Tab,
};
pub use update::{current_settings_category, update, SHORTCUT_ENTRIES};
