//! Error type mirroring the status split used by the C++ database.

use thiserror::Error;

/// Database error categories.
///
/// Variants correspond to the C++ `StatusCode` values the persistence contract
/// documents for these operations.
#[derive(Debug, Error)]
pub enum DbError {
    /// Invalid argument or out-of-range parameter (maps to `StatusCode::InvalidArg`).
    #[error("invalid argument: {0}")]
    InvalidArg(String),
    /// Requested row or entity does not exist (maps to `StatusCode::NotFound`).
    #[error("not found: {0}")]
    NotFound(String),
    /// Unique constraint or name collision (maps to `StatusCode::AlreadyExists`).
    #[error("already exists: {0}")]
    AlreadyExists(String),
    /// The state sidecar's own failures: `ioError` in `src/db/state_store.cpp`, which
    /// the C++ reports as `StatusCode::Io` rather than as a database error.
    #[error("{0}")]
    Io(String),
    /// Underlying SQLite error from `rusqlite`.
    #[error("database error: {0}")]
    Sqlite(#[from] rusqlite::Error),
}

impl DbError {
    /// Creates a [`DbError::InvalidArg`] with the given message.
    #[must_use]
    pub fn invalid_arg(message: impl Into<String>) -> Self {
        Self::InvalidArg(message.into())
    }

    /// Creates a [`DbError::NotFound`] with the given message.
    #[must_use]
    pub fn not_found(message: impl Into<String>) -> Self {
        Self::NotFound(message.into())
    }

    /// Creates a [`DbError::Io`] with the given message.
    #[must_use]
    pub fn io(message: impl Into<String>) -> Self {
        Self::Io(message.into())
    }
}

/// Crate result alias.
pub type Result<T> = std::result::Result<T, DbError>;
