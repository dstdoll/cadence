//! Converts Apple's protected fMP4 into the clear equivalent a stock demuxer plays.
//!
//! Streaming playback feeds the player one track as a single fragmented MP4. Two things stand
//! between the HLS package and that file:
//!
//! * the init segment declares `enca` sample entries (one per key) wrapping the real `alac`
//!   entry in a `sinf`; a demuxer treats those as DRM-protected and refuses to output samples;
//! * each fragment's samples are encrypted in place (`cbcs`), described by `senc`/`saiz`/`saio`.
//!
//! [`clear_init`] rewrites the sample entries; [`clear_fragment`] decrypts the samples and blanks
//! the encryption boxes. A fragment keeps its exact byte length, so the position of every
//! segment in the clear stream is known from the playlist before any of it is downloaded.

use crate::boxes::{boxed, child, children, u32_at};
use crate::parse::{Fragment, InitSegment, ParseError};

#[derive(Debug)]
pub enum ClearError {
    Parse(ParseError),
    /// The per-sample decryptor reported a failure; the string is its message.
    Decrypt(String),
    /// A `senc` subsample table describes more bytes than its sample holds.
    SubsampleOutOfRange { sample: usize },
    /// A clear sample changed length but the fragment's `trun` cannot describe the new layout:
    /// the run carries no per-sample `sample_size`, or it is the first run of its `traf` and has
    /// no `data_offset` to anchor the rebuilt `mdat`.
    UnsupportedVariableLayout { sample: usize },
    /// The rebuilt segment no longer fits the 32-bit box size the input used.
    SegmentTooLarge,
}

impl From<ParseError> for ClearError {
    fn from(e: ParseError) -> Self {
        ClearError::Parse(e)
    }
}

/// The container boxes on the way from the file root to the sample descriptions.
const PATH_TO_STSD: [&[u8; 4]; 5] = [b"moov", b"trak", b"mdia", b"minf", b"stbl"];

/// Rewrites an init segment so every protected audio entry becomes its original format.
///
/// `enca` entries turn into the codec named by their `sinf/frma` (ALAC) with the `sinf` removed,
/// and any `pssh` is dropped. Entry count and order are preserved because fragments refer to
/// them by index (`tfhd` sample description index).
pub fn clear_init(init: &[u8]) -> Result<Vec<u8>, ParseError> {
    rewrite_level(init, 0)
}

fn rewrite_level(data: &[u8], depth: usize) -> Result<Vec<u8>, ParseError> {
    let boxes = children(data);
    let consumed = boxes.last().map_or(0, |b| b.body_start + b.body.len());
    if consumed != data.len() {
        return Err(ParseError::Truncated("init segment box"));
    }
    let mut out = Vec::with_capacity(data.len());
    for b in boxes {
        if depth < PATH_TO_STSD.len() && &b.kind == PATH_TO_STSD[depth] {
            out.extend(boxed(&b.kind, &rewrite_level(b.body, depth + 1)?));
        } else if depth == PATH_TO_STSD.len() && &b.kind == b"stsd" {
            out.extend(boxed(b"stsd", &clear_stsd(b.body)?));
        } else if depth == 1 && &b.kind == b"pssh" {
            // Key-system data; with it present a player asks for a DRM session.
        } else {
            out.extend_from_slice(&data[b.start..b.body_start + b.body.len()]);
        }
    }
    Ok(out)
}

fn clear_stsd(body: &[u8]) -> Result<Vec<u8>, ParseError> {
    // Full-box header and entry count, then the entries.
    let header = body.get(..8).ok_or(ParseError::Truncated("stsd"))?;
    let mut out = header.to_vec();
    for entry in children(&body[8..]) {
        if &entry.kind != b"enca" && &entry.kind != b"encv" {
            out.extend(boxed(&entry.kind, entry.body));
            continue;
        }
        // AudioSampleEntry fixed fields (28 bytes) or VisualSampleEntry (78); child boxes follow.
        let fixed_len = if &entry.kind == b"encv" { 78 } else { 28 };
        let fixed = entry.body.get(..fixed_len).ok_or(ParseError::Truncated(if fixed_len == 78 { "visual sample entry" } else { "audio sample entry" }))?;
        let extensions = &entry.body[fixed_len..];
        let format = child(extensions, b"sinf")
            .and_then(|sinf| child(sinf.body, b"frma"))
            .and_then(|frma| frma.body.get(..4))
            .ok_or(ParseError::Missing("sinf/frma"))?;
        let mut kind = [0u8; 4];
        kind.copy_from_slice(format);
        let mut clear = fixed.to_vec();
        for ext in children(extensions).into_iter().filter(|b| &b.kind != b"sinf") {
            clear.extend(boxed(&ext.kind, ext.body));
        }
        out.extend(boxed(&kind, &clear));
    }
    Ok(out)
}

/// Decrypts every sample of `fragment` inside `segment`, which must be the slice it was parsed
/// from. `decrypt` receives each protected byte range and transforms it in place.
pub fn decrypt_samples<F>(segment: &mut [u8], fragment: &Fragment, mut decrypt: F) -> Result<(), ClearError>
where
    F: FnMut(&mut [u8]) -> Result<(), String>,
{
    for (index, sample) in fragment.samples.iter().enumerate() {
        let start = sample.offset;
        let end = start + sample.size as usize;
        let bytes = segment.get_mut(start..end).ok_or(ParseError::SampleOutOfRange { sample: index })?;
        if sample.subsamples.is_empty() {
            // No subsample table: the whole sample is protected.
            decrypt(bytes).map_err(ClearError::Decrypt)?;
            continue;
        }
        let mut at = 0usize;
        for &(clear, protected) in &sample.subsamples {
            at += clear as usize;
            let stop = at + protected as usize;
            let range = bytes.get_mut(at..stop).ok_or(ClearError::SubsampleOutOfRange { sample: index })?;
            if !range.is_empty() {
                decrypt(range).map_err(ClearError::Decrypt)?;
            }
            at = stop;
        }
    }
    Ok(())
}

/// Like [decrypt_samples], but hands each **whole sample** to `decrypt` and ignores the `senc`
/// subsample table. Video FairPlay encrypts per NAL with Apple's KD, so the KD entry point wants
/// the complete AVCC sample; splitting it into cbcs ranges produces corrupt frames.
pub fn decrypt_samples_whole<F>(segment: &mut [u8], fragment: &Fragment, mut decrypt: F) -> Result<(), ClearError>
where
    F: FnMut(&mut [u8]) -> Result<(), String>,
{
    for (index, sample) in fragment.samples.iter().enumerate() {
        let start = sample.offset;
        let end = start + sample.size as usize;
        let bytes = segment.get_mut(start..end).ok_or(ParseError::SampleOutOfRange { sample: index })?;
        decrypt(bytes).map_err(ClearError::Decrypt)?;
    }
    Ok(())
}

/// Returns `segment` (a `moof` and its `mdat`) with its samples decrypted and its encryption
/// boxes blanked. The result has the same length and the same sample layout as the input.
pub fn clear_fragment<F>(segment: &[u8], init: &InitSegment, decrypt: F) -> Result<Vec<u8>, ClearError>
where
    F: FnMut(&mut [u8]) -> Result<(), String>,
{
    let fragment = crate::parse::parse_fragment(segment, init)?;
    let mut out = segment.to_vec();
    decrypt_samples(&mut out, &fragment, decrypt)?;
    for at in encryption_box_kinds(segment) {
        out[at..at + 4].copy_from_slice(b"free");
    }
    Ok(out)
}

fn clear_fragment_whole<F>(segment: &[u8], init: &InitSegment, decrypt: &mut F) -> Result<Vec<u8>, ClearError>
where
    F: FnMut(&mut [u8]) -> Result<(), String>,
{
    let fragment = crate::parse::parse_fragment(segment, init)?;
    let mut out = segment.to_vec();
    decrypt_samples_whole(&mut out, &fragment, decrypt)?;
    for at in encryption_box_kinds(segment) {
        out[at..at + 4].copy_from_slice(b"free");
    }
    Ok(out)
}

/// Clears one HLS media segment: every `moof`+`mdat` pair in it is decrypted, and boxes that
/// carry no samples (`styp`, `prft`, `emsg`...) pass through untouched. Same length as the input.
pub fn clear_segment<F>(segment: &[u8], init: &InitSegment, mut decrypt: F) -> Result<Vec<u8>, ClearError>
where
    F: FnMut(&mut [u8]) -> Result<(), String>,
{
    clear_segment_impl(segment, init, &mut decrypt, false)
}

/// [clear_segment] for video: whole AVCC samples go to the video KD entry point, not subsample ranges.
pub fn clear_segment_video<F>(segment: &[u8], init: &InitSegment, mut decrypt: F) -> Result<Vec<u8>, ClearError>
where
    F: FnMut(&mut [u8]) -> Result<(), String>,
{
    clear_segment_impl(segment, init, &mut decrypt, true)
}

fn clear_segment_impl<F>(segment: &[u8], init: &InitSegment, decrypt: &mut F, whole: bool) -> Result<Vec<u8>, ClearError>
where
    F: FnMut(&mut [u8]) -> Result<(), String>,
{
    let top = children(segment);
    let consumed = top.last().map_or(0, |b| b.body_start + b.body.len());
    if consumed != segment.len() {
        return Err(ParseError::Truncated("media segment box").into());
    }
    let end_of = |i: usize| top[i].body_start + top[i].body.len();
    let mut out = Vec::with_capacity(segment.len());
    let mut fragments = 0usize;
    let mut i = 0usize;
    while i < top.len() {
        if &top[i].kind != b"moof" {
            out.extend_from_slice(&segment[top[i].start..end_of(i)]);
            i += 1;
            continue;
        }
        let mdat = (i + 1..top.len())
            .find(|&j| &top[j].kind == b"mdat")
            .ok_or(ParseError::Missing("mdat after moof"))?;
        if whole {
            out.extend(clear_fragment_whole(&segment[top[i].start..end_of(mdat)], init, &mut *decrypt)?);
        } else {
            out.extend(clear_fragment(&segment[top[i].start..end_of(mdat)], init, &mut *decrypt)?);
        }
        fragments += 1;
        i = mdat + 1;
    }
    if fragments == 0 {
        return Err(ParseError::Missing("moof").into());
    }
    Ok(out)
}

/// [clear_segment] for video whose clear samples may be a different length than the protected
/// ones returned by the KD.
///
/// FairPlay's video KD entry point returns a whole clear AVCC sample, and that sample can be one
/// byte longer or a few bytes shorter than the protected sample it came from. An in-place
/// transform cannot express that, so this path rebuilds each `mdat` from the clear samples and
/// patches, inside the still same-sized `moof`, only the fields that describe where they live:
///
/// * each `trun`'s `data_offset` (flag `0x000001`), recomputed as
///   `moof_size + mdat_header + cursor` **relative to the start of its `moof`**;
/// * each sample's `sample_size` (flag `0x000200`), whenever its clear length differs.
///
/// Runs keep their order, `cursor` advances by the clear lengths, and each following
/// `moof`+`mdat` pair is simply appended after the previous one: its own offsets stay valid
/// because they are relative to its `moof`, even though its absolute position moved.
///
/// As in [clear_segment_video], every sample is handed to `decrypt` whole (the complete AVCC
/// sample, not its `senc` subsample ranges) and the returned bytes become the clear sample.
///
/// The `moof` must use `default-base-is-moof` (an absolute `base_data_offset` is rejected by the
/// fragment parser) and every first run of a `traf` that changes layout must carry a
/// `data_offset`. Encryption boxes are blanked exactly as [clear_segment] does. Unlike
/// [clear_segment_video], the returned segment's length may differ from the input's.
pub fn clear_segment_video_variable(
    segment: &[u8],
    init: &InitSegment,
    decrypt: &mut impl FnMut(&[u8]) -> Result<Vec<u8>, String>,
) -> Result<Vec<u8>, ClearError> {
    let top = children(segment);
    let consumed = top.last().map_or(0, |b| b.body_start + b.body.len());
    if consumed != segment.len() {
        return Err(ParseError::Truncated("media segment box").into());
    }
    let end_of = |i: usize| top[i].body_start + top[i].body.len();
    let mut out = Vec::with_capacity(segment.len());
    let mut fragments = 0usize;
    let mut i = 0usize;
    while i < top.len() {
        if &top[i].kind != b"moof" {
            out.extend_from_slice(&segment[top[i].start..end_of(i)]);
            i += 1;
            continue;
        }
        let mdat = (i + 1..top.len())
            .find(|&j| &top[j].kind == b"mdat")
            .ok_or(ParseError::Missing("mdat after moof"))?;
        out.extend(clear_fragment_video_variable(&segment[top[i].start..end_of(mdat)], init, decrypt)?);
        fragments += 1;
        i = mdat + 1;
    }
    if fragments == 0 {
        return Err(ParseError::Missing("moof").into());
    }
    Ok(out)
}

/// The per-`trun` map the variable-length clear needs: how samples are grouped and where the
/// fields that describe their layout sit inside the segment.
struct TrunPlan {
    /// The run is the first one of its `traf`, so a missing `data_offset` cannot be inferred
    /// from a previous run.
    first_in_traf: bool,
    count: usize,
    /// Offset of the `data_offset` field, when the flags carry one.
    data_offset_at: Option<usize>,
    /// Offset of each `sample_size` field, in sample order; empty when the run has no 0x000200.
    size_fields: Vec<usize>,
}

/// Clears one `moof`+`mdat` pair. `segment` must start at the `moof`.
fn clear_fragment_video_variable(
    segment: &[u8],
    init: &InitSegment,
    decrypt: &mut impl FnMut(&[u8]) -> Result<Vec<u8>, String>,
) -> Result<Vec<u8>, ClearError> {
    let top = children(segment);
    let moof = top.first().filter(|b| &b.kind == b"moof").ok_or(ParseError::Missing("moof"))?;
    let mdat_index = (1..top.len()).find(|&j| &top[j].kind == b"mdat").ok_or(ParseError::Missing("mdat after moof"))?;
    let moof_end = moof.body_start + moof.body.len();
    let mdat_start = top[mdat_index].start;
    let mdat_header = top[mdat_index].body_start - mdat_start;

    let fragment = crate::parse::parse_fragment(segment, init)?;
    let runs = plan_truns(segment)?;
    let planned: usize = runs.iter().map(|run| run.count).sum();
    if planned != fragment.samples.len() {
        return Err(ParseError::Truncated("trun").into());
    }

    // Decrypt every sample whole, in run order, while recording the clear length of each one.
    let mut payload = Vec::with_capacity(fragment.samples.iter().map(|s| s.size as usize).sum());
    let mut clear_sizes = Vec::with_capacity(fragment.samples.len());
    for (index, sample) in fragment.samples.iter().enumerate() {
        let end = sample.offset.checked_add(sample.size as usize).ok_or(ParseError::SampleOutOfRange { sample: index })?;
        let encrypted = segment.get(sample.offset..end).ok_or(ParseError::SampleOutOfRange { sample: index })?;
        let clear = decrypt(encrypted).map_err(ClearError::Decrypt)?;
        let size = u32::try_from(clear.len()).map_err(|_| ClearError::UnsupportedVariableLayout { sample: index })?;
        clear_sizes.push(size);
        payload.extend_from_slice(&clear);
    }
    let layout_changed = fragment.samples.iter().zip(&clear_sizes).any(|(sample, &size)| sample.size != size);

    // The moof keeps its length: only u32 fields inside it are rewritten.
    let mut moof_out = segment[..moof_end].to_vec();
    for at in encryption_box_kinds(segment) {
        if let Some(kind) = moof_out.get_mut(at..at + 4) {
            kind.copy_from_slice(b"free");
        }
    }
    if layout_changed {
        // The first clear byte of the new mdat, relative to the start of the moof (which is the
        // start of `segment`). Any boxes the fragment carries between moof and mdat stay put.
        let payload_at = mdat_start + mdat_header;
        let mut cursor = 0usize;
        let mut sample = 0usize;
        for run in &runs {
            let run_bytes: usize = clear_sizes[sample..sample + run.count].iter().map(|&size| size as usize).sum();
            match run.data_offset_at {
                Some(at) => {
                    let offset = payload_at.checked_add(cursor).ok_or(ClearError::SegmentTooLarge)?;
                    let offset = u32::try_from(offset).map_err(|_| ClearError::SegmentTooLarge)?;
                    let field = moof_out.get_mut(at..at + 4).ok_or(ParseError::Truncated("trun"))?;
                    field.copy_from_slice(&offset.to_be_bytes());
                }
                // A later run without an offset continues where the previous one ended, which
                // is exactly where the rebuilt mdat puts it.
                None if run.first_in_traf => return Err(ClearError::UnsupportedVariableLayout { sample }),
                None => {}
            }
            for (index, at) in run.size_fields.iter().enumerate() {
                let field = moof_out.get_mut(*at..*at + 4).ok_or(ParseError::Truncated("trun"))?;
                field.copy_from_slice(&clear_sizes[sample + index].to_be_bytes());
            }
            // Runs without per-sample sizes fall back to the `tfhd`/`trex` default; there is no
            // field to rewrite, so the layout can only stay valid if every length matched it.
            if run.size_fields.len() != run.count {
                for index in 0..run.count {
                    if clear_sizes[sample + index] != fragment.samples[sample + index].size {
                        return Err(ClearError::UnsupportedVariableLayout { sample: sample + index });
                    }
                }
            }
            cursor += run_bytes;
            sample += run.count;
        }
    }

    let mdat = build_mdat(mdat_header, &payload)?;
    let mut out = Vec::with_capacity(moof_out.len() + (mdat_start - moof_end) + mdat.len());
    out.extend_from_slice(&moof_out);
    out.extend_from_slice(&segment[moof_end..mdat_start]);
    out.extend_from_slice(&mdat);
    Ok(out)
}

/// Walks the `moof`'s `traf`/`trun` boxes and records the sample layout in the same order
/// [crate::parse::parse_fragment] yields samples: `traf` order, then `trun` order.
fn plan_truns(segment: &[u8]) -> Result<Vec<TrunPlan>, ParseError> {
    let moof = child(segment, b"moof").ok_or(ParseError::Missing("moof"))?;
    let mut runs = Vec::new();
    for traf in children(moof.body).into_iter().filter(|b| &b.kind == b"traf") {
        let mut first_in_traf = true;
        for trun in children(traf.body).into_iter().filter(|b| &b.kind == b"trun") {
            let body = trun.body;
            let flags = u32_at(body, 0).ok_or(ParseError::Truncated("trun"))? & 0x00FF_FFFF;
            let count = u32_at(body, 4).ok_or(ParseError::Truncated("trun"))? as usize;
            // trun body start, from the start of `segment`.
            let body_at = moof.body_start + traf.body_start + trun.body_start;
            let mut at = 8usize;
            let mut data_offset_at = None;
            if flags & 0x1 != 0 {
                data_offset_at = Some(body_at + at);
                at += 4;
            }
            if flags & 0x4 != 0 {
                at += 4; // first_sample_flags: no sample follows it
            }
            let stride = [0x100u32, 0x200, 0x400, 0x800].iter().filter(|&&bit| flags & bit != 0).count() * 4;
            let need = stride.checked_mul(count).and_then(|n| n.checked_add(at)).ok_or(ParseError::Truncated("trun"))?;
            if need > body.len() {
                return Err(ParseError::Truncated("trun"));
            }
            let mut size_fields = if flags & 0x200 != 0 { Vec::with_capacity(count) } else { Vec::new() };
            let mut field_at = at;
            for _ in 0..count {
                if flags & 0x100 != 0 {
                    field_at += 4; // duration
                }
                if flags & 0x200 != 0 {
                    size_fields.push(body_at + field_at);
                    field_at += 4;
                }
                if flags & 0x400 != 0 {
                    field_at += 4; // sample_flags
                }
                if flags & 0x800 != 0 {
                    field_at += 4; // composition time offset
                }
            }
            runs.push(TrunPlan { first_in_traf, count, data_offset_at, size_fields });
            first_in_traf = false;
        }
    }
    Ok(runs)
}

/// Serialises the rebuilt `mdat`, keeping the input's 8- or 16-byte header shape.
fn build_mdat(header: usize, payload: &[u8]) -> Result<Vec<u8>, ClearError> {
    let mut out = Vec::with_capacity(header + payload.len());
    if header == 16 {
        out.extend_from_slice(&1u32.to_be_bytes());
        out.extend_from_slice(b"mdat");
        out.extend_from_slice(&(payload.len() as u64 + 16).to_be_bytes());
    } else {
        let total = payload.len().checked_add(8).ok_or(ClearError::SegmentTooLarge)?;
        let size = u32::try_from(total).map_err(|_| ClearError::SegmentTooLarge)?;
        out.extend_from_slice(&size.to_be_bytes());
        out.extend_from_slice(b"mdat");
    }
    out.extend_from_slice(payload);
    Ok(out)
}

/// Offsets of the four-character type of every box in the `moof` that only makes sense for
/// protected samples. Retyping them to `free` keeps all sizes and offsets intact; a demuxer
/// that meets `saiz`/`senc` under a clear sample entry would otherwise reject the fragment.
fn encryption_box_kinds(segment: &[u8]) -> Vec<usize> {
    let mut out = Vec::new();
    let Some(moof) = child(segment, b"moof") else { return out };
    for traf in children(moof.body).into_iter().filter(|b| &b.kind == b"traf") {
        let traf_at = moof.body_start + traf.body_start;
        for b in children(traf.body) {
            let blank = match &b.kind {
                b"senc" | b"saiz" | b"saio" => true,
                // Sample groups are generic; only the encryption grouping is dropped.
                b"sbgp" | b"sgpd" => b.body.get(4..8) == Some(b"seig".as_slice()),
                _ => false,
            };
            if blank {
                out.push(traf_at + b.start + 4);
            }
        }
    }
    out
}

/// Builds a `sidx` box indexing consecutive segments that start right after the box.
///
/// `segments` holds each segment's `(byte length, duration in timescale units)`. A demuxer uses
/// it to map a seek time to a byte offset, which lets playback jump to a segment that has not
/// been fetched yet.
pub fn build_sidx(timescale: u32, segments: &[(u32, u32)]) -> Vec<u8> {
    let mut body = vec![0u8; 4]; // version 0, flags 0
    body.extend(1u32.to_be_bytes()); // reference_ID: the single track
    body.extend(timescale.to_be_bytes());
    body.extend(0u32.to_be_bytes()); // earliest_presentation_time
    body.extend(0u32.to_be_bytes()); // first_offset: segments follow immediately
    body.extend(0u16.to_be_bytes());
    body.extend((segments.len() as u16).to_be_bytes());
    for &(size, duration) in segments {
        body.extend((size & 0x7FFF_FFFF).to_be_bytes()); // reference_type 0 (media)
        body.extend(duration.to_be_bytes());
        body.extend(0x9000_0000u32.to_be_bytes()); // starts with a sync sample (SAP type 1)
    }
    boxed(b"sidx", &body)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::parse::{parse_fragment, parse_init};

    const COOKIE: [u8; 24] = [
        0, 0, 16, 0, 0, 24, 40, 10, 14, 2, 0, 255, 0, 0, 96, 4, 0, 32, 76, 192, 0, 0, 172, 68,
    ];

    fn full(kind: &[u8; 4], rest: &[u8]) -> Vec<u8> {
        boxed(kind, &[&[0u8; 4][..], rest].concat())
    }

    /// An init segment with `entries` protected ALAC entries, shaped like Apple's.
    fn protected_init(entries: usize) -> Vec<u8> {
        protected_init_of(entries, b"alac", full(b"alac", &COOKIE), 0)
    }

    /// An E-AC-3 JOC `dec3` body: 768 kbps, one independent substream, 48 kHz, 5.1 core, JOC.
    const DEC3: [u8; 7] = [0x18, 0x00, 0x20, 0x0F, 0x00, 0x01, 0x10];

    /// Like Apple's Dolby Atmos init: protected `enca` entries wrapping `ec-3` with its `dec3`.
    fn protected_atmos_init(entries: usize) -> Vec<u8> {
        protected_init_of(entries, b"ec-3", boxed(b"dec3", &DEC3), 48_000)
    }

    fn protected_init_of(entries: usize, format: &[u8; 4], config: Vec<u8>, rate: u32) -> Vec<u8> {
        let tenc = full(b"tenc", &[0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
        let sinf = boxed(b"sinf", &[boxed(b"frma", format), full(b"schm", b"cbcs\0\x01\0\0"), boxed(b"schi", &tenc)].concat());
        let mut fixed = vec![0u8; 28];
        fixed[7] = 1; // data reference index
        fixed[17] = 2; // channels
        fixed[19] = 16; // sample size
        fixed[24..28].copy_from_slice(&(rate << 16).to_be_bytes());
        let entry = boxed(b"enca", &[fixed, config, sinf].concat());
        let mut stsd = (entries as u32).to_be_bytes().to_vec();
        (0..entries).for_each(|_| stsd.extend(&entry));
        let stbl = boxed(b"stbl", &full(b"stsd", &stsd));
        let mut mdhd = vec![0u8; 8];
        mdhd.extend(44100u32.to_be_bytes());
        mdhd.extend([0u8; 8]);
        let mdia = boxed(b"mdia", &[full(b"mdhd", &mdhd), boxed(b"minf", &stbl)].concat());
        let trex = full(b"trex", &[&1u32.to_be_bytes()[..], &1u32.to_be_bytes(), &4096u32.to_be_bytes(), &[0u8; 8]].concat());
        let moov = boxed(b"moov", &[boxed(b"trak", &mdia), full(b"pssh", &[7u8; 20]), boxed(b"mvex", &trex)].concat());
        [boxed(b"ftyp", b"iso5\0\0\0\0isom"), moov].concat()
    }

    /// One `moof`+`mdat` with two runs of `sizes`, protected with a full-sample subsample table.
    fn protected_fragment(sizes: &[u32]) -> Vec<u8> {
        let (first, second) = sizes.split_at(sizes.len() / 2);
        let senc_body = {
            let mut b = (sizes.len() as u32).to_be_bytes().to_vec();
            for s in sizes {
                b.extend(1u16.to_be_bytes());
                b.extend(0u16.to_be_bytes());
                b.extend(s.to_be_bytes());
            }
            b
        };
        let build = |data_offset: u32| -> Vec<u8> {
            let run = |sizes: &[u32], offset: Option<u32>| {
                let mut b = vec![0, 0, 2, u8::from(offset.is_some())];
                b.extend((sizes.len() as u32).to_be_bytes());
                if let Some(o) = offset {
                    b.extend(o.to_be_bytes());
                }
                sizes.iter().for_each(|s| b.extend(s.to_be_bytes()));
                boxed(b"trun", &b)
            };
            let tfhd = boxed(b"tfhd", &[&[0u8, 2, 0, 2][..], &1u32.to_be_bytes(), &2u32.to_be_bytes()].concat());
            let senc = boxed(b"senc", &[&[0u8, 0, 0, 2][..], &senc_body].concat());
            let saiz = full(b"saiz", &[8, 0, 0, 0, sizes.len() as u8]);
            let traf = boxed(b"traf", &[tfhd, senc, saiz, run(first, Some(data_offset)), run(second, None)].concat());
            boxed(b"moof", &traf)
        };
        let moof_len = build(0).len() as u32;
        let payload: Vec<u8> = (0..sizes.iter().sum::<u32>()).map(|i| (i % 251) as u8).collect();
        [build(moof_len + 8), boxed(b"mdat", &payload)].concat()
    }

    #[test]
    fn dolby_atmos_init_parses_and_clears_like_alac() {
        let init = protected_atmos_init(2);
        let parsed = parse_init(&init).unwrap();
        assert_eq!(&parsed.codec, b"ec-3");
        assert_eq!(parsed.cookie, DEC3.to_vec());
        assert_eq!((parsed.sample_rate, parsed.channels, parsed.bit_depth), (48_000, 2, 16));
        let clear = clear_init(&init).unwrap();
        for needle in [&b"enca"[..], b"sinf", b"frma", b"tenc", b"pssh"] {
            assert!(!clear.windows(4).any(|w| w == needle), "{:?} survived", std::str::from_utf8(needle));
        }
        assert!(clear.windows(4).any(|w| w == b"ec-3") && clear.windows(4).any(|w| w == b"dec3"));
        assert_eq!(parse_init(&clear).unwrap().cookie, DEC3.to_vec());
        // Its fragments decrypt through the same path as ALAC's.
        let fragment = parse_fragment(&protected_fragment(&[100, 200, 300, 400]), &parsed).unwrap();
        assert_eq!(fragment.samples.len(), 4);
    }

    #[test]
    fn dolby_atmos_muxes_into_an_m4a_with_its_dec3() {
        let dir = std::env::temp_dir().join(format!("cadence-ec3-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("atmos.m4a");
        let spec = crate::TrackSpec { codec: *b"ec-3", cookie: DEC3.to_vec(), channels: 2, sample_rate: 48_000, bit_depth: 16 };
        let mut muxer = crate::Mp4Muxer::create(&path, spec.clone()).unwrap();
        muxer.add_sample(&[0x0B, 0x77, 1, 2, 3], 1536).unwrap();
        muxer.finish().unwrap();
        let file = std::fs::read(&path).unwrap();
        std::fs::remove_dir_all(&dir).ok();
        let entry = file.windows(4).position(|w| w == b"ec-3").expect("ec-3 sample entry");
        let dec3 = file.windows(4).position(|w| w == b"dec3").expect("dec3 box");
        assert!(dec3 > entry);
        assert_eq!(&file[dec3 + 4..dec3 + 4 + DEC3.len()], &DEC3);
        let parsed = parse_init(&file[file.windows(4).position(|w| w == b"moov").unwrap() - 4..]).unwrap();
        assert_eq!((&parsed.codec, parsed.cookie.clone(), parsed.sample_rate), (b"ec-3", DEC3.to_vec(), 48_000));
        // A dec3 too short to be real is refused rather than written.
        assert!(crate::Mp4Muxer::create(&path, crate::TrackSpec { cookie: vec![0x18], ..spec }).is_err());
    }

    #[test]
    fn clear_init_unwraps_every_protected_entry() {
        let init = protected_init(2);
        let clear = clear_init(&init).unwrap();
        assert!(clear.len() < init.len());
        for needle in [&b"enca"[..], b"sinf", b"frma", b"tenc", b"pssh"] {
            assert!(!clear.windows(4).any(|w| w == needle), "{:?} survived", std::str::from_utf8(needle));
        }
        // Still one entry per key, and the codec parameters are unchanged.
        let stsd_at = clear.windows(4).position(|w| w == b"stsd").unwrap();
        assert_eq!(&clear[stsd_at + 8..stsd_at + 12], &2u32.to_be_bytes());
        let (before, after) = (parse_init(&init).unwrap(), parse_init(&clear).unwrap());
        assert_eq!(after.cookie, before.cookie);
        assert_eq!((after.sample_rate, after.channels, after.bit_depth, after.timescale), (44100, 2, 24, 44100));
        assert_eq!(after.per_sample_iv_size, 0);
        // Every box size up the tree was recomputed: the file walks cleanly to its end.
        let top = children(&clear);
        assert_eq!(top.last().map(|b| b.body_start + b.body.len()), Some(clear.len()));
    }

    #[test]
    fn clear_init_rejects_a_truncated_init() {
        let init = protected_init(1);
        assert_eq!(clear_init(&init[..init.len() - 3]), Err(ParseError::Truncated("init segment box")));
    }

    #[test]
    fn clear_fragment_decrypts_in_place_and_blanks_encryption_boxes() {
        let init = parse_init(&protected_init(2)).unwrap();
        let sizes = [5u32, 7, 3, 11, 2];
        let segment = protected_fragment(&sizes);
        let clear = clear_fragment(&segment, &init, |buf| {
            buf.iter_mut().for_each(|b| *b ^= 0x5A);
            Ok(())
        })
        .unwrap();

        assert_eq!(clear.len(), segment.len());
        let before = parse_fragment(&segment, &init).unwrap();
        // The clear fragment parses to the same sample layout, minus the subsample tables.
        let after = parse_fragment(&clear, &init).unwrap();
        assert_eq!(after.samples.len(), sizes.len());
        for (a, b) in after.samples.iter().zip(&before.samples) {
            assert_eq!((a.offset, a.size, a.duration), (b.offset, b.size, b.duration));
            assert!(a.subsamples.is_empty());
        }
        // Every payload byte was transformed exactly once; nothing outside the samples moved.
        let payload_at = before.samples[0].offset;
        assert_eq!(&clear[..payload_at - 8], &{
            let mut head = segment[..payload_at - 8].to_vec();
            for needle in [&b"senc"[..], b"saiz"] {
                let at = head.windows(4).position(|w| w == needle).unwrap();
                head[at..at + 4].copy_from_slice(b"free");
            }
            head
        }[..]);
        assert!(clear[payload_at..].iter().zip(&segment[payload_at..]).all(|(c, s)| *c == *s ^ 0x5A));
    }

    #[test]
    fn clear_segment_handles_several_fragments_and_passes_other_boxes_through() {
        let init = parse_init(&protected_init(2)).unwrap();
        let (a, b) = (protected_fragment(&[6, 6]), protected_fragment(&[9, 4, 4]));
        let styp = boxed(b"styp", b"msdh\0\0\0\0");
        let segment = [styp.clone(), a.clone(), b.clone()].concat();
        let xor = |buf: &mut [u8]| {
            buf.iter_mut().for_each(|v| *v ^= 0x5A);
            Ok(())
        };
        let clear = clear_segment(&segment, &init, xor).unwrap();
        let expected = [styp, clear_fragment(&a, &init, xor).unwrap(), clear_fragment(&b, &init, xor).unwrap()].concat();
        assert_eq!(clear, expected);
        assert_eq!(clear.len(), segment.len());
        // A segment cut short must fail rather than come back partly decrypted.
        assert!(matches!(
            clear_segment(&segment[..segment.len() - 1], &init, xor),
            Err(ClearError::Parse(ParseError::Truncated("media segment box")))
        ));
    }

    #[test]
    fn clear_fragment_reports_a_decryptor_failure() {
        let init = parse_init(&protected_init(1)).unwrap();
        let segment = protected_fragment(&[4, 4]);
        let result = clear_fragment(&segment, &init, |_| Err("bad key".to_string()));
        assert!(matches!(result, Err(ClearError::Decrypt(message)) if message == "bad key"));
    }

    /// A synthetic protected video init: `encv` wrapping `avc1` with an `avcC` and a `tenc`.
    fn protected_video_init() -> Vec<u8> {
        let tenc = full(b"tenc", &[0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
        let sinf = boxed(b"sinf", &[boxed(b"frma", b"avc1"), full(b"schm", b"cbcs\0\x01\0\0"), boxed(b"schi", &tenc)].concat());
        let mut fixed = vec![0u8; 78];
        fixed[7] = 1; // data reference index
        fixed[24..26].copy_from_slice(&640u16.to_be_bytes());
        fixed[26..28].copy_from_slice(&360u16.to_be_bytes());
        // A parameter-set blob; the clear path only carries it through.
        let avcc = boxed(b"avcC", &[1, 0x64, 0x00, 0x28, 0xFF, 0xE1, 0x00, 0x02, 0x67, 0x64, 0x01, 0x00, 0x02, 0x68, 0xEE]);
        let entry = boxed(b"encv", &[fixed, avcc, sinf].concat());
        let mut stsd = 1u32.to_be_bytes().to_vec();
        stsd.extend(entry);
        let stbl = boxed(b"stbl", &full(b"stsd", &stsd));
        let mut mdhd = vec![0u8; 8];
        mdhd.extend(600u32.to_be_bytes());
        mdhd.extend([0u8; 8]);
        let mdia = boxed(b"mdia", &[full(b"mdhd", &mdhd), boxed(b"minf", &stbl)].concat());
        let trex = full(b"trex", &[&1u32.to_be_bytes()[..], &1u32.to_be_bytes(), &0u32.to_be_bytes(), &0u32.to_be_bytes(), &[0u8; 4]].concat());
        let moov = boxed(b"moov", &[boxed(b"trak", &mdia), boxed(b"mvex", &trex)].concat());
        [boxed(b"ftyp", b"iso5\0\0\0\0isom"), moov].concat()
    }

    /// One synthetic `moof`+`mdat`: one `traf`, one `trun` per entry of `runs`, every sample
    /// carrying its duration and size. Like Apple's, only the first run carries a `data_offset`
    /// unless `all_data_offsets` asks for one on every run.
    struct VariableFragment {
        bytes: Vec<u8>,
        moof_len: usize,
        old_payload: Vec<u8>,
        /// Absolute offset of each run's `data_offset` field, in run order, for the runs that
        /// carry one.
        data_offsets: Vec<usize>,
        /// Absolute offset of each `sample_size` field, in sample order.
        size_fields: Vec<usize>,
    }

    fn variable_fragment(runs: &[&[u32]]) -> VariableFragment {
        variable_fragment_full(runs, true, false)
    }

    fn variable_fragment_with(runs: &[&[u32]], first_data_offset: bool) -> VariableFragment {
        variable_fragment_full(runs, first_data_offset, false)
    }

    fn variable_fragment_full(runs: &[&[u32]], first_data_offset: bool, all_data_offsets: bool) -> VariableFragment {
        let all_sizes: Vec<u32> = runs.iter().flat_map(|run| run.iter().copied()).collect();
        let old_payload: Vec<u8> = (0..all_sizes.iter().sum::<u32>() as usize).map(|i| (i * 37 + 11) as u8).collect();
        let run_bytes: Vec<u32> = runs.iter().map(|run| run.iter().sum()).collect();
        let has_offset: Vec<bool> = (0..runs.len()).map(|index| (index == 0 && first_data_offset) || all_data_offsets).collect();
        let senc_body = {
            let mut body = (all_sizes.len() as u32).to_be_bytes().to_vec();
            for size in &all_sizes {
                body.extend(1u16.to_be_bytes()); // one subsample
                body.extend(0u16.to_be_bytes()); // clear bytes
                body.extend(size.to_be_bytes()); // protected bytes
            }
            body
        };
        let build = |data_offsets: &[u32]| -> (Vec<u8>, Vec<usize>, Vec<usize>) {
            let tfhd = boxed(b"tfhd", &[&[0u8, 2, 0, 0][..], &1u32.to_be_bytes()].concat());
            let senc = boxed(b"senc", &[&[0u8, 0, 0, 2][..], &senc_body].concat());
            let saiz = full(b"saiz", &[8, 0, 0, 0, all_sizes.len() as u8]);
            let saio = full(b"saio", &[0, 0, 0, 1, 0, 0, 0, 0]);
            let sbgp = full(b"sbgp", &[b"seig".as_slice(), &1u32.to_be_bytes(), &(all_sizes.len() as u32).to_be_bytes(), &1u32.to_be_bytes()].concat());
            // First trun body byte, from the start of the segment: moof and traf headers, then
            // the boxes that precede the truns.
            let mut trun_at = 8 + 8 + tfhd.len() + senc.len() + saiz.len() + saio.len() + sbgp.len();
            let mut truns = Vec::new();
            let mut data_offset_fields = Vec::new();
            let mut size_fields = Vec::new();
            for (index, sizes) in runs.iter().enumerate() {
                let flags: u32 = 0x0300 | u32::from(has_offset[index]);
                let mut body = vec![0u8];
                body.extend_from_slice(&flags.to_be_bytes()[1..]);
                body.extend((sizes.len() as u32).to_be_bytes());
                let body_at = trun_at + 8;
                if has_offset[index] {
                    data_offset_fields.push(body_at + 8);
                    body.extend(data_offsets[index].to_be_bytes());
                }
                let fields_at = body_at + 8 + if has_offset[index] { 4 } else { 0 };
                for (sample, &size) in sizes.iter().enumerate() {
                    size_fields.push(fields_at + 4 + 8 * sample);
                    body.extend(1000u32.to_be_bytes()); // duration
                    body.extend(size.to_be_bytes());
                }
                let trun = boxed(b"trun", &body);
                trun_at += trun.len();
                truns.push(trun);
            }
            (boxed(b"moof", &boxed(b"traf", &[tfhd, senc, saiz, saio, sbgp, truns.concat()].concat())), data_offset_fields, size_fields)
        };
        let placeholder: Vec<u32> = (0..runs.len()).map(|_| 0).collect();
        let moof_len = build(&placeholder).0.len();
        let mut cursor = 0u32;
        let old_offsets: Vec<u32> = (0..runs.len())
            .map(|index| {
                let value = if has_offset[index] { moof_len as u32 + 8 + cursor } else { 0 };
                cursor += run_bytes[index];
                value
            })
            .collect();
        let (moof, data_offsets, size_fields) = build(&old_offsets);
        let mdat = boxed(b"mdat", &old_payload);
        VariableFragment { bytes: [moof, mdat].concat(), moof_len, old_payload, data_offsets, size_fields }
    }

    /// KD stand-in: the clear sample is 1 byte longer for 10, 2 shorter for 20, and different
    /// again for 30/40, with contents derived from the input so a shifted sample is detectable.
    fn varying_decrypt(buf: &[u8]) -> Result<Vec<u8>, String> {
        let clear_len = match buf.len() {
            10 => 11,
            20 => 18,
            30 => 32,
            40 => 38,
            n => return Err(format!("unexpected sample of {n} bytes")),
        };
        Ok((0..clear_len).map(|i| buf[i % buf.len()] ^ 0x5A).collect())
    }

    fn expected_clear_payload(old_payload: &[u8], old_sizes: &[u32], clear_sizes: &[u32]) -> Vec<u8> {
        let mut out = Vec::new();
        let mut at = 0usize;
        for (&old_size, &clear_size) in old_sizes.iter().zip(clear_sizes) {
            let sample = &old_payload[at..at + old_size as usize];
            out.extend((0..clear_size as usize).map(|i| sample[i % sample.len()] ^ 0x5A));
            at += old_size as usize;
        }
        out
    }

    fn assert_encryption_boxes_blank(segment: &[u8], clear: &[u8]) {
        let boxes = encryption_box_kinds(segment);
        assert_eq!(boxes.len(), 4, "senc, saiz, saio and sbgp(seig) are all blanked");
        for at in boxes {
            assert!(
                matches!(&segment[at..at + 4], b"senc" | b"saiz" | b"saio" | b"sbgp"),
                "unexpected box at {at}: {:?}",
                &segment[at..at + 4]
            );
            assert_eq!(&clear[at..at + 4], b"free");
        }
    }

    #[test]
    fn variable_video_clear_rebuilds_mdat_and_repairs_run_offsets() {
        let init = parse_init(&protected_video_init()).unwrap();
        assert!(init.video);
        let fragment = variable_fragment(&[&[10, 20], &[30, 40]]);
        let clear_sizes = [11u32, 18, 32, 38];
        let clear = clear_segment_video_variable(&fragment.bytes, &init, &mut varying_decrypt).unwrap();

        // The moof kept its length; only the mdat grew by the sum of the deltas (+1-2+2-2 = -1).
        assert_eq!(clear.len(), fragment.bytes.len() - 1);
        assert_eq!(clear.len() - fragment.moof_len - 8, clear_sizes.iter().sum::<u32>() as usize);
        // Both runs point into the rebuilt payload, one after the other, in sample order.
        let parsed = parse_fragment(&clear, &init).unwrap();
        assert_eq!(parsed.samples.len(), 4);
        let mut at = fragment.moof_len + 8;
        for (sample, &size) in parsed.samples.iter().zip(&clear_sizes) {
            assert_eq!((sample.offset, sample.size, sample.duration), (at, size, 1000));
            at += size as usize;
        }
        // The payload is the concatenation of the clear samples, in run order.
        let expected = expected_clear_payload(&fragment.old_payload, &[10, 20, 30, 40], &clear_sizes);
        assert_eq!(&clear[fragment.moof_len + 8..], &expected[..]);
        assert_encryption_boxes_blank(&fragment.bytes, &clear);
    }

    #[test]
    fn variable_video_clear_rewrites_every_trun_data_offset() {
        let init = parse_init(&protected_video_init()).unwrap();
        // Both runs carry a `data_offset`; the second run's cursor moves when the first shrinks.
        let fragment = variable_fragment_full(&[&[10, 20], &[30, 40]], true, true);
        let clear = clear_segment_video_variable(&fragment.bytes, &init, &mut varying_decrypt).unwrap();
        let read = |data: &[u8], at: usize| u32::from_be_bytes(data[at..at + 4].try_into().unwrap());

        // Old first run: 30 protected bytes; new one: 29 clear bytes.
        assert_eq!(read(&fragment.bytes, fragment.data_offsets[0]), (fragment.moof_len + 8) as u32);
        assert_eq!(read(&fragment.bytes, fragment.data_offsets[1]), (fragment.moof_len + 8 + 30) as u32);
        assert_eq!(read(&clear, fragment.data_offsets[0]), (fragment.moof_len + 8) as u32);
        assert_eq!(read(&clear, fragment.data_offsets[1]), (fragment.moof_len + 8 + 29) as u32);

        // Every `sample_size` field now carries the clear length.
        let clear_sizes = [11u32, 18, 32, 38];
        for (&at, &size) in fragment.size_fields.iter().zip(&clear_sizes) {
            assert_eq!(read(&clear, at), size);
        }
        // The parser resolves the same layout from the patched fields.
        let parsed = parse_fragment(&clear, &init).unwrap();
        let offsets: Vec<usize> = parsed.samples.iter().map(|sample| sample.offset).collect();
        assert_eq!(
            offsets,
            vec![fragment.moof_len + 8, fragment.moof_len + 8 + 11, fragment.moof_len + 8 + 29, fragment.moof_len + 8 + 29 + 32]
        );
    }

    #[test]
    fn variable_video_clear_keeps_later_moof_offsets_relative_to_its_own_moof() {
        let init = parse_init(&protected_video_init()).unwrap();
        let fragment = variable_fragment(&[&[10, 20], &[30, 40]]);
        let styp = boxed(b"styp", b"msdh\0\0\0\0");
        let clear_one = clear_segment_video_variable(&fragment.bytes, &init, &mut varying_decrypt).unwrap();
        // The first pair shrinks by one byte, so the second pair starts one byte earlier.
        let segment = [styp.clone(), fragment.bytes.clone(), fragment.bytes.clone()].concat();
        let clear = clear_segment_video_variable(&segment, &init, &mut varying_decrypt).unwrap();
        assert_eq!(clear, [styp, clear_one.clone(), clear_one.clone()].concat());
        assert_eq!(clear.len(), segment.len() - 2);
        // The second moof's offsets still resolve inside its own (shifted) pair.
        let second = styp_len(&clear) + clear_one.len();
        let parsed = parse_fragment(&clear[second..], &init).unwrap();
        assert_eq!(parsed.samples[0].offset, fragment.moof_len + 8);
    }

    fn styp_len(clear: &[u8]) -> usize {
        u32::from_be_bytes(clear[..4].try_into().unwrap()) as usize
    }

    #[test]
    fn variable_video_clear_accepts_unchanged_sample_lengths() {
        let init = parse_init(&protected_video_init()).unwrap();
        let fragment = variable_fragment(&[&[10, 20], &[30, 40]]);
        let expected = clear_segment_video(&fragment.bytes, &init, |buf| {
            buf.iter_mut().for_each(|b| *b ^= 0x5A);
            Ok(())
        })
        .unwrap();
        let clear = clear_segment_video_variable(&fragment.bytes, &init, &mut |buf: &[u8]| {
            Ok(buf.iter().map(|b| b ^ 0x5A).collect())
        })
        .unwrap();
        assert_eq!(clear, expected);
    }

    #[test]
    fn variable_video_clear_rejects_a_layout_it_cannot_describe() {
        let init = parse_init(&protected_video_init()).unwrap();
        // No `data_offset` on the first run: with a shifted payload there is nowhere to point it.
        let fragment = variable_fragment_with(&[&[10, 20], &[30, 40]], false);
        let result = clear_segment_video_variable(&fragment.bytes, &init, &mut varying_decrypt);
        assert!(matches!(result, Err(ClearError::UnsupportedVariableLayout { sample: 0 })));
        // A decryptor failure comes back with its message, before any layout work.
        let fragment = variable_fragment(&[&[10, 20], &[30, 40]]);
        let result = clear_segment_video_variable(&fragment.bytes, &init, &mut |_: &[u8]| Err("bad key".to_string()));
        assert!(matches!(result, Err(ClearError::Decrypt(message)) if message == "bad key"));
    }

    #[test]
    fn sidx_indexes_segments_from_the_end_of_the_box() {
        let sidx = build_sidx(44100, &[(2_616_851, 659_456), (1_177_792, 326_849)]);
        assert_eq!(sidx.len(), 12 + 20 + 2 * 12);
        assert_eq!(&sidx[4..8], b"sidx");
        assert_eq!(&sidx[16..20], &44100u32.to_be_bytes());
        assert_eq!(&sidx[30..32], &2u16.to_be_bytes());
        assert_eq!(&sidx[32..36], &2_616_851u32.to_be_bytes());
        assert_eq!(&sidx[36..40], &659_456u32.to_be_bytes());
        assert_eq!(&sidx[40..44], &0x9000_0000u32.to_be_bytes());
    }
}
