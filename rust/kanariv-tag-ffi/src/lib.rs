use std::ffi::{c_char, c_int, CStr, CString};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;

/// C ABI mirror of `kanariv_tag::CoverArt` (owned buffers freed via `kanariv_tag_free_cover`).
#[repr(C)]
pub struct KanarivCoverArt {
    pub data: *mut u8,
    pub len: usize,
    pub mime: *mut c_char,
}

/// C ABI mirror of `kanariv_tag::Fields`.
#[repr(C)]
pub struct KanarivTagFields {
    pub title: *const c_char,
    pub artist: *const c_char,
    pub album: *const c_char,
    pub album_artist: *const c_char,
    pub genre: *const c_char,
    pub year: i32,
    pub track_num: i32,
    pub disc_num: i32,
}

const ERR_OK: c_int = 0;
const ERR_INVALID_ARG: c_int = 1;
const ERR_IO: c_int = 2;
const ERR_INTERNAL: c_int = 3;

unsafe fn cstr_or_empty<'a>(ptr: *const c_char) -> &'a str {
    if ptr.is_null() {
        return "";
    }
    unsafe { CStr::from_ptr(ptr) }.to_str().unwrap_or("")
}

unsafe fn write_err(err_buf: *mut c_char, err_cap: usize, msg: &str) {
    if err_buf.is_null() || err_cap == 0 {
        return;
    }
    let bytes = msg.as_bytes();
    let copy_len = bytes.len().min(err_cap - 1);
    unsafe {
        std::ptr::copy_nonoverlapping(bytes.as_ptr(), err_buf.cast::<u8>(), copy_len);
        *err_buf.add(copy_len) = 0;
    }
}

/// Returns whether `kanariv-tag` supports writing tags for `path`'s extension.
///
/// # Safety
/// `path` must be null or a valid null-terminated UTF-8/platform C string.
#[no_mangle]
pub unsafe extern "C" fn kanariv_tag_can_write(path: *const c_char) -> bool {
    if path.is_null() {
        return false;
    }
    catch_unwind(AssertUnwindSafe(|| {
        let s = unsafe { CStr::from_ptr(path) }.to_string_lossy();
        kanariv_tag::can_write(Path::new(s.as_ref()))
    }))
    .unwrap_or(false)
}

/// Writes `fields` to the audio file at `path` via `kanariv-tag` (`lofty`).
///
/// Returns `0` on success, `1` for invalid argument / unsupported format,
/// `2` for I/O or parse/save failure, and `3` if an internal panic occurred.
///
/// # Safety
/// `path` and all non-null string pointers in `fields` must be valid
/// null-terminated UTF-8 C strings; `err_buf` (if non-null) must have
/// capacity for at least `err_cap` bytes.
#[no_mangle]
pub unsafe extern "C" fn kanariv_tag_write(
    path: *const c_char,
    fields: *const KanarivTagFields,
    err_buf: *mut c_char,
    err_cap: usize,
) -> c_int {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<(), (c_int, String)> {
        if path.is_null() || fields.is_null() {
            return Err((ERR_INVALID_ARG, "null path or fields pointer".to_string()));
        }
        let path_str = unsafe { CStr::from_ptr(path) }
            .to_str()
            .map_err(|_| (ERR_INVALID_ARG, "path is not valid UTF-8".to_string()))?;
        let f = unsafe { &*fields };
        let tag_fields = kanariv_tag::Fields {
            title: unsafe { cstr_or_empty(f.title) },
            artist: unsafe { cstr_or_empty(f.artist) },
            album: unsafe { cstr_or_empty(f.album) },
            album_artist: unsafe { cstr_or_empty(f.album_artist) },
            genre: unsafe { cstr_or_empty(f.genre) },
            year: f.year,
            track: f.track_num,
            disc: f.disc_num,
        };
        kanariv_tag::write(Path::new(path_str), &tag_fields).map_err(|err| {
            let code = match err {
                kanariv_tag::Error::Unsupported(_) => ERR_INVALID_ARG,
                kanariv_tag::Error::Unreadable(_) | kanariv_tag::Error::SaveFailed(_) => ERR_IO,
            };
            (code, err.message())
        })
    }));

    match result {
        Ok(Ok(())) => ERR_OK,
        Ok(Err((code, msg))) => {
            unsafe { write_err(err_buf, err_cap, &msg) };
            code
        }
        Err(_) => {
            unsafe { write_err(err_buf, err_cap, "kanariv-tag-ffi panicked") };
            ERR_INTERNAL
        }
    }
}

/// Extracts front cover art from `path` into `out` via `kanariv-tag`.
///
/// Returns `true` when cover art is present (caller must release buffers with
/// `kanariv_tag_free_cover`), or `false` when absent or on error.
///
/// # Safety
/// `path` must be null or a valid null-terminated UTF-8 C string; `out` must
/// be non-null and properly aligned for `KanarivCoverArt`.
#[no_mangle]
pub unsafe extern "C" fn kanariv_tag_read_cover(
    path: *const c_char,
    out: *mut KanarivCoverArt,
) -> bool {
    if path.is_null() || out.is_null() {
        return false;
    }
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(path_str) = (unsafe { CStr::from_ptr(path) }).to_str() else {
            return false;
        };
        let Some(cover) = kanariv_tag::read_cover(Path::new(path_str)) else {
            return false;
        };
        let Ok(mime) = CString::new(cover.mime) else {
            return false;
        };
        let boxed = cover.data.into_boxed_slice();
        let len = boxed.len();
        let data = Box::into_raw(boxed).cast::<u8>();
        unsafe {
            *out = KanarivCoverArt {
                data,
                len,
                mime: mime.into_raw(),
            };
        }
        true
    }))
    .unwrap_or(false)
}

/// Frees buffers returned by `kanariv_tag_read_cover`.
///
/// # Safety
/// `cover` must be null or point to a `KanarivCoverArt` populated by
/// `kanariv_tag_read_cover` that has not already been freed.
#[no_mangle]
pub unsafe extern "C" fn kanariv_tag_free_cover(cover: *mut KanarivCoverArt) {
    if cover.is_null() {
        return;
    }
    unsafe {
        let c = &mut *cover;
        if !c.data.is_null() {
            let slice = std::ptr::slice_from_raw_parts_mut(c.data, c.len);
            drop(Box::from_raw(slice));
            c.data = std::ptr::null_mut();
            c.len = 0;
        }
        if !c.mime.is_null() {
            drop(CString::from_raw(c.mime));
            c.mime = std::ptr::null_mut();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::ffi::CString;

    #[test]
    fn can_write_checks_extensions_and_null() {
        assert!(!unsafe { kanariv_tag_can_write(std::ptr::null()) });

        let mp3 = CString::new("song.mp3").unwrap();
        assert!(unsafe { kanariv_tag_can_write(mp3.as_ptr()) });

        let flac = CString::new("song.FLAC").unwrap();
        assert!(unsafe { kanariv_tag_can_write(flac.as_ptr()) });

        let txt = CString::new("notes.txt").unwrap();
        assert!(!unsafe { kanariv_tag_can_write(txt.as_ptr()) });
    }

    #[test]
    fn write_rejects_null_and_unsupported() {
        let mut err = [0 as c_char; 128];
        let code = unsafe {
            kanariv_tag_write(
                std::ptr::null(),
                std::ptr::null(),
                err.as_mut_ptr(),
                err.len(),
            )
        };
        assert_eq!(code, ERR_INVALID_ARG);

        let txt = CString::new("notes.txt").unwrap();
        let fields = KanarivTagFields {
            title: std::ptr::null(),
            artist: std::ptr::null(),
            album: std::ptr::null(),
            album_artist: std::ptr::null(),
            genre: std::ptr::null(),
            year: 0,
            track_num: 0,
            disc_num: 0,
        };
        let code = unsafe {
            kanariv_tag_write(txt.as_ptr(), &raw const fields, err.as_mut_ptr(), err.len())
        };
        assert_eq!(code, ERR_INVALID_ARG);
    }
}
