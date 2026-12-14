use std::ffi::{c_char, c_void, CStr};
use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;

type JNIEnv = *const *const *const c_void;
type JObject = *mut c_void;
type JString = *mut c_void;

type GetStringUTFCharsFn = unsafe extern "C" fn(JNIEnv, JString, *mut u8) -> *const c_char;
type ReleaseStringUTFCharsFn = unsafe extern "C" fn(JNIEnv, JString, *const c_char);

const JNI_GET_STRING_UTF_CHARS: usize = 169;
const JNI_RELEASE_STRING_UTF_CHARS: usize = 170;

const MAX_HEADER_READ: u64 = 16 * 1024 * 1024;
const MAX_COVER_BYTES: usize = 12 * 1024 * 1024;

struct PicCandidate {
    front_cover: bool,
    bytes: Vec<u8>,
}

fn consider(best: &mut Option<PicCandidate>, front_cover: bool, bytes: Vec<u8>) {
    if bytes.len() < 32 || bytes.len() > MAX_COVER_BYTES || !looks_like_image(&bytes) {
        return;
    }
    let replace = match best {
        None => true,
        Some(cur) => {
            if front_cover != cur.front_cover {
                front_cover
            } else {
                bytes.len() > cur.bytes.len()
            }
        }
    };
    if replace {
        *best = Some(PicCandidate { front_cover, bytes });
    }
}

fn looks_like_image(b: &[u8]) -> bool {
    if b.len() < 12 {
        return false;
    }
    // JPEG
    if b[0] == 0xff && b[1] == 0xd8 && b[2] == 0xff {
        return true;
    }
    // PNG
    if b[0..8] == [0x89, b'P', b'N', b'G', 0x0d, 0x0a, 0x1a, 0x0a] {
        return true;
    }
    // WebP (RIFF....WEBP)
    if &b[0..4] == b"RIFF" && &b[8..12] == b"WEBP" {
        return true;
    }
    false
}

fn decode_mutf8(bytes: &[u8]) -> String {
    if let Ok(s) = std::str::from_utf8(bytes) {
        return s.to_owned();
    }
    // Decode JNI Modified UTF-8 (including 6-byte surrogate pairs) into UTF-16 then String.
    let mut units: Vec<u16> = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        let b0 = bytes[i];
        if b0 < 0x80 {
            units.push(b0 as u16);
            i += 1;
        } else if (b0 & 0xe0) == 0xc0 && i + 1 < bytes.len() {
            let b1 = bytes[i + 1];
            let cp = (((b0 & 0x1f) as u16) << 6) | ((b1 & 0x3f) as u16);
            units.push(cp);
            i += 2;
        } else if (b0 & 0xf0) == 0xe0 && i + 2 < bytes.len() {
            let b1 = bytes[i + 1];
            let b2 = bytes[i + 2];
            let cp = (((b0 & 0x0f) as u16) << 12)
                | (((b1 & 0x3f) as u16) << 6)
                | ((b2 & 0x3f) as u16);
            units.push(cp);
            i += 3;
        } else {
            units.push(0xfffd);
            i += 1;
        }
    }
    String::from_utf16_lossy(&units)
}

unsafe fn jstring_to_string(env: JNIEnv, js: JString) -> Option<String> {
    if env.is_null() || js.is_null() {
        return None;
    }
    let table = *env;
    if table.is_null() {
        return None;
    }
    let get_fn: GetStringUTFCharsFn = std::mem::transmute(*table.add(JNI_GET_STRING_UTF_CHARS));
    let rel_fn: ReleaseStringUTFCharsFn =
        std::mem::transmute(*table.add(JNI_RELEASE_STRING_UTF_CHARS));
    let ptr = get_fn(env, js, std::ptr::null_mut());
    if ptr.is_null() {
        return None;
    }
    let raw = CStr::from_ptr(ptr).to_bytes().to_vec();
    rel_fn(env, js, ptr);
    Some(decode_mutf8(&raw))
}

fn read_u32_be(data: &[u8], off: usize) -> Option<u32> {
    let s = data.get(off..off + 4)?;
    Some(u32::from_be_bytes([s[0], s[1], s[2], s[3]]))
}

fn read_u24_be(data: &[u8], off: usize) -> Option<usize> {
    let s = data.get(off..off + 3)?;
    Some(((s[0] as usize) << 16) | ((s[1] as usize) << 8) | (s[2] as usize))
}

fn read_synchsafe(data: &[u8], off: usize) -> Option<usize> {
    let s = data.get(off..off + 4)?;
    Some(
        ((s[0] as usize & 0x7f) << 21)
            | ((s[1] as usize & 0x7f) << 14)
            | ((s[2] as usize & 0x7f) << 7)
            | (s[3] as usize & 0x7f),
    )
}

fn parse_id3v2_cover(data: &[u8]) -> Option<Vec<u8>> {
    if data.len() < 10 || &data[0..3] != b"ID3" {
        return None;
    }
    let ver = data[3];
    let flags = data[5];
    let tag_end = 10usize.saturating_add(read_synchsafe(data, 6)?).min(data.len());
    let mut off = 10usize;
    if (flags & 0x40) != 0 && off + 4 <= tag_end {
        let ext = if ver == 4 {
            read_synchsafe(data, off)?
        } else {
            read_u32_be(data, off)? as usize + 4
        };
        off = off.saturating_add(ext);
    }

    let mut best: Option<PicCandidate> = None;

    if ver == 2 {
        while off + 6 <= tag_end {
            let id = &data[off..off + 3];
            if id == [0, 0, 0] {
                break;
            }
            let size = read_u24_be(data, off + 3)?;
            if size == 0 || off + 6 + size > tag_end {
                break;
            }
            let payload = &data[off + 6..off + 6 + size];
            if id == b"PIC" && payload.len() > 6 {
                let enc = payload[0];
                let pic_type = payload[4];
                let mut p = 5usize;
                if enc == 1 || enc == 2 {
                    while p + 1 < payload.len() && !(payload[p] == 0 && payload[p + 1] == 0) {
                        p += 2;
                    }
                    p = p.saturating_add(2);
                } else {
                    while p < payload.len() && payload[p] != 0 {
                        p += 1;
                    }
                    p = p.saturating_add(1);
                }
                if p < payload.len() {
                    consider(&mut best, pic_type == 3, payload[p..].to_vec());
                }
            }
            off += 6 + size;
        }
    } else {
        while off + 10 <= tag_end {
            let id = &data[off..off + 4];
            if id == [0, 0, 0, 0] {
                break;
            }
            let mut size = if ver == 4 {
                read_synchsafe(data, off + 4)?
            } else {
                read_u32_be(data, off + 4)? as usize
            };
            // Some taggers write raw u32 sizes even in ID3v2.4 frames.
            if ver == 4 && off + 10 + size > tag_end {
                if let Some(raw_sz) = read_u32_be(data, off + 4).map(|v| v as usize) {
                    if raw_sz > 0 && off + 10 + raw_sz <= tag_end {
                        size = raw_sz;
                    }
                }
            }
            if size == 0 || off + 10 + size > tag_end {
                break;
            }
            let payload = &data[off + 10..off + 10 + size];
            if id == b"APIC" && payload.len() > 4 {
                let enc = payload[0];
                let mut p = 1usize;
                while p < payload.len() && payload[p] != 0 {
                    p += 1;
                }
                let pic_type = payload.get(p + 1).copied().unwrap_or(0);
                p = p.saturating_add(2);
                if enc == 1 || enc == 2 {
                    while p + 1 < payload.len() && !(payload[p] == 0 && payload[p + 1] == 0) {
                        p += 2;
                    }
                    p = p.saturating_add(2);
                } else {
                    while p < payload.len() && payload[p] != 0 {
                        p += 1;
                    }
                    p = p.saturating_add(1);
                }
                if p < payload.len() {
                    consider(&mut best, pic_type == 3, payload[p..].to_vec());
                }
            }
            off += 10 + size;
        }
    }

    best.map(|c| c.bytes)
}

fn parse_flac_picture_block(block: &[u8]) -> Option<(bool, Vec<u8>)> {
    let pic_type = read_u32_be(block, 0)?;
    let mime_len = read_u32_be(block, 4)? as usize;
    let desc_off = 8usize.saturating_add(mime_len);
    let desc_len = read_u32_be(block, desc_off)? as usize;
    let data_len_off = desc_off.saturating_add(4 + desc_len + 16);
    let pic_len = read_u32_be(block, data_len_off)? as usize;
    let pic_start = data_len_off + 4;
    let pic_end = pic_start.saturating_add(pic_len);
    if pic_len == 0 || pic_end > block.len() {
        return None;
    }
    Some((pic_type == 3, block[pic_start..pic_end].to_vec()))
}

fn parse_flac_cover(data: &[u8]) -> Option<Vec<u8>> {
    if data.len() < 8 || &data[0..4] != b"fLaC" {
        return None;
    }
    let mut best: Option<PicCandidate> = None;
    let mut off = 4usize;
    while off + 4 <= data.len() {
        let header = data[off];
        let is_last = (header & 0x80) != 0;
        let block_type = header & 0x7f;
        let len = read_u24_be(data, off + 1)?;
        off += 4;
        if off + len > data.len() {
            break;
        }
        if block_type == 6 {
            if let Some((front, pic)) = parse_flac_picture_block(&data[off..off + len]) {
                consider(&mut best, front, pic);
            }
        }
        off += len;
        if is_last {
            break;
        }
    }
    best.map(|c| c.bytes)
}

fn base64_decode(input: &[u8]) -> Vec<u8> {
    fn val(b: u8) -> Option<u32> {
        match b {
            b'A'..=b'Z' => Some((b - b'A') as u32),
            b'a'..=b'z' => Some((b - b'a' + 26) as u32),
            b'0'..=b'9' => Some((b - b'0' + 52) as u32),
            b'+' => Some(62),
            b'/' => Some(63),
            _ => None,
        }
    }
    let mut out = Vec::with_capacity((input.len() * 3) / 4);
    let mut acc = 0u32;
    let mut bits = 0u8;
    for &b in input {
        if b == b'=' {
            break;
        }
        if let Some(v) = val(b) {
            acc = (acc << 6) | v;
            bits += 6;
            if bits >= 8 {
                bits -= 8;
                out.push(((acc >> bits) & 0xff) as u8);
            }
        }
    }
    out
}

fn parse_ogg_cover(data: &[u8]) -> Option<Vec<u8>> {
    if data.len() < 32 || &data[0..4] != b"OggS" {
        return None;
    }
    let marker = b"METADATA_BLOCK_PICTURE=";
    let mut best: Option<PicCandidate> = None;
    let mut pos = 0usize;
    while pos + marker.len() < data.len() {
        let matched = data[pos..pos + marker.len()]
            .iter()
            .zip(marker.iter())
            .all(|(a, b)| a.to_ascii_uppercase() == *b);
        if matched {
            let start = pos + marker.len();
            let mut end = start;
            while end < data.len() {
                let c = data[end];
                if matches!(c, b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'+' | b'/' | b'=') {
                    end += 1;
                } else {
                    break;
                }
            }
            if end > start + 64 {
                let raw = base64_decode(&data[start..end]);
                if let Some((front, pic)) = parse_flac_picture_block(&raw) {
                    consider(&mut best, front, pic);
                }
            }
            pos = end;
        } else {
            pos += 1;
        }
    }
    best.map(|c| c.bytes)
}

fn scan_mp4_boxes(file: &mut File, start: u64, end: u64, depth: u8, best: &mut Option<PicCandidate>) {
    if depth > 6 || start + 8 > end {
        return;
    }
    let mut pos = start;
    let mut hdr = [0u8; 16];
    while pos + 8 <= end {
        if file.seek(SeekFrom::Start(pos)).is_err() {
            break;
        }
        if file.read_exact(&mut hdr[..8]).is_err() {
            break;
        }
        let sz32 = u32::from_be_bytes([hdr[0], hdr[1], hdr[2], hdr[3]]) as u64;
        let kind = [hdr[4], hdr[5], hdr[6], hdr[7]];
        let (hdr_len, box_size) = if sz32 == 1 {
            if file.read_exact(&mut hdr[8..16]).is_err() {
                break;
            }
            (16u64, u64::from_be_bytes([hdr[8], hdr[9], hdr[10], hdr[11], hdr[12], hdr[13], hdr[14], hdr[15]]))
        } else if sz32 == 0 {
            (8u64, end - pos)
        } else {
            (8u64, sz32)
        };
        if box_size < hdr_len || pos + box_size > end {
            break;
        }
        let body_start = pos + hdr_len;
        let body_end = pos + box_size;
        match &kind {
            b"moov" | b"udta" | b"ilst" | b"covr" => {
                scan_mp4_boxes(file, body_start, body_end, depth + 1, best);
            }
            b"meta" => {
                // `meta` is a FullBox (4-byte version+flags before child atoms).
                if body_start + 4 < body_end {
                    scan_mp4_boxes(file, body_start + 4, body_end, depth + 1, best);
                }
            }
            b"data" => {
                // `data` atom: 4-byte type indicator + 4-byte locale + raw image payload.
                if body_start + 8 < body_end {
                    let payload_len = (body_end - (body_start + 8)) as usize;
                    if payload_len >= 32 && payload_len <= MAX_COVER_BYTES {
                        if file.seek(SeekFrom::Start(body_start + 8)).is_ok() {
                            let mut buf = vec![0u8; payload_len];
                            if file.read_exact(&mut buf).is_ok() {
                                consider(best, true, buf);
                            }
                        }
                    }
                }
            }
            _ => {}
        }
        pos += box_size;
    }
}

fn parse_mp4_cover(file: &mut File) -> Option<Vec<u8>> {
    let total = file.metadata().ok()?.len();
    let mut best: Option<PicCandidate> = None;
    scan_mp4_boxes(file, 0, total, 0, &mut best);
    best.map(|c| c.bytes)
}

fn extract_from_file(mut file: File, out_path: &Path) -> bool {
    let mut magic = [0u8; 12];
    if file.read_exact(&mut magic).is_err() {
        return false;
    }
    let _ = file.seek(SeekFrom::Start(0));

    let cover = if &magic[4..8] == b"ftyp" {
        parse_mp4_cover(&mut file)
    } else {
        let mut buf = Vec::new();
        let _ = file.take(MAX_HEADER_READ).read_to_end(&mut buf);
        parse_id3v2_cover(&buf)
            .or_else(|| parse_flac_cover(&buf))
            .or_else(|| parse_ogg_cover(&buf))
    };

    if let Some(bytes) = cover {
        if let Some(parent) = out_path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        return fs::write(out_path, &bytes).is_ok();
    }
    false
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_onda_player_MainActivity_extractEmbeddedCover(
    env: JNIEnv,
    _cls: JObject,
    audio_path: JString,
    out_path: JString,
) -> i32 {
    let Some(in_str) = jstring_to_string(env, audio_path) else {
        return 0;
    };
    let Some(out_str) = jstring_to_string(env, out_path) else {
        return 0;
    };
    if let Ok(file) = File::open(Path::new(&in_str)) {
        if extract_from_file(file, Path::new(&out_str)) {
            return 1;
        }
    }
    0
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_onda_player_MainActivity_extractEmbeddedCoverFd(
    env: JNIEnv,
    _cls: JObject,
    fd: i32,
    out_path: JString,
) -> i32 {
    if fd < 0 {
        return 0;
    }
    let Some(out_str) = jstring_to_string(env, out_path) else {
        return 0;
    };
    let proc_fd = format!("/proc/self/fd/{}", fd);
    if let Ok(file) = File::open(proc_fd) {
        if extract_from_file(file, Path::new(&out_str)) {
            return 1;
        }
    }
    0
}
