//! Device enumeration, the bridged legacy-index rule, and the coarse tone entry.

use kanariv_core_bridge::{Code, CoreHost};

#[test]
fn enumeration_is_repeatable_without_an_attached_engine() {
    // The C++ DB archive needs the same bundled SQLite the Rust store links.
    let _store = kanariv_db::Store::open_in_memory().expect("shared SQLite bundle");
    let host = CoreHost::create();
    let first = host.list_devices().expect("enumerate");
    let again = host.list_devices().expect("enumerate again");
    assert_eq!(first, again, "one unchanged host reports one device list");
    assert!(
        first.iter().filter(|device| device.is_default).count() <= 1,
        "the backend marks at most one default"
    );
}

#[test]
fn the_cpp_owns_the_legacy_index_spelling() {
    let host = CoreHost::create();
    for (text, want) in [
        ("", None),
        ("auto", None),
        ("0", Some(0)),
        ("00", Some(0)),
        ("7", Some(7)),
        ("4294967295", Some(u32::MAX)),
        ("4294967296", None),
        ("00000000000", None),
        ("+1", None),
        ("-1", None),
        (" 1", None),
        ("1x", None),
    ] {
        assert_eq!(host.legacy_device_index(text), want, "{text:?}");
    }
}

#[test]
fn an_unattached_host_can_check_an_output_without_sound() {
    let host = CoreHost::create();
    host.test_device("auto", false)
        .expect("enumeration-only checking needs no engine or output");
    host.test_device("not-a-device", false)
        .expect("reference resolution belongs to the Rust daemon");
}

#[test]
fn a_realtime_thread_is_refused_by_every_device_entry() {
    let error = std::thread::spawn(|| {
        let mut host = CoreHost::create();
        host.forbid_current_thread();
        host.list_devices()
            .expect_err("the facade refuses enumeration")
    })
    .join()
    .expect("the bridge reports refusals, never panics");
    assert_eq!(error.code, Code::State);
    assert_eq!(
        error.message,
        "list_devices: realtime threads must not enter the bridge"
    );

    let error = std::thread::spawn(|| {
        let mut host = CoreHost::create();
        host.forbid_current_thread();
        host.test_device("auto", false)
            .expect_err("the facade refuses an output check")
    })
    .join()
    .expect("the bridge reports refusals, never panics");
    assert_eq!(error.code, Code::State);
    assert_eq!(
        error.message,
        "test_device: realtime threads must not enter the bridge"
    );

    let index = std::thread::spawn(|| {
        let mut host = CoreHost::create();
        host.forbid_current_thread();
        host.legacy_device_index("0")
    })
    .join()
    .expect("the bridge reports refusals, never panics");
    assert_eq!(index, None, "a forbidden thread cannot borrow the C++ rule");
}
