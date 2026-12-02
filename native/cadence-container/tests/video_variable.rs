//! Un segmento de video sintetico con el init real de Apple (`tests/data/video_init.mp4`):
//! `encv`/`avc1`, `cbcs`, `senc` sin IV por muestra y dos `trun` (el primero con `data_offset`).
//! El KD falso devuelve muestras claras de largo distinto y el segmento limpiado debe seguir
//! siendo un fMP4 bien formado, con cada `trun` apuntando al `mdat` reconstruido.
use cadence_container::{
    clear_init, clear_segment_video_variable, parse_fragment, parse_init, ClearError, InitSegment,
};

const INIT: &[u8] = include_bytes!("data/video_init.mp4");

fn boxed(kind: &[u8; 4], body: &[u8]) -> Vec<u8> {
    let mut out = ((body.len() + 8) as u32).to_be_bytes().to_vec();
    out.extend_from_slice(kind);
    out.extend_from_slice(body);
    out
}

/// A full box: version/flags (zero) and then `rest`.
fn full(kind: &[u8; 4], rest: &[u8]) -> Vec<u8> {
    boxed(kind, &[&[0u8; 4][..], rest].concat())
}

/// One `moof`+`mdat` laid out like Apple's video: `mfhd`, one `traf` with a
/// default-base-is-moof `tfhd`, `senc`/`saiz`/`saio`/`sbgp(seig)`/`sgpd(seig)`, a first `trun`
/// with `data_offset` and a second one without it.
struct Fragment {
    bytes: Vec<u8>,
    moof_len: usize,
    sizes: Vec<u32>,
    payload: Vec<u8>,
}

fn fragment(runs: &[&[u32]]) -> Fragment {
    let sizes: Vec<u32> = runs.iter().flat_map(|run| run.iter().copied()).collect();
    let total: usize = sizes.iter().map(|&s| s as usize).sum();
    let payload: Vec<u8> = (0..total).map(|i| (i * 31 + 7) as u8).collect();
    let senc_body = {
        let mut body = (sizes.len() as u32).to_be_bytes().to_vec();
        for size in &sizes {
            body.extend(1u16.to_be_bytes()); // one subsample
            body.extend(0u16.to_be_bytes()); // clear bytes
            body.extend(size.to_be_bytes()); // protected bytes
        }
        body
    };
    let build = |data_offset: u32| -> Vec<u8> {
        let mut truns = Vec::new();
        for (index, run) in runs.iter().enumerate() {
            let first = index == 0;
            let flags: u32 = if first { 0x0201 } else { 0x0200 };
            let mut body = vec![0u8];
            body.extend_from_slice(&flags.to_be_bytes()[1..]);
            body.extend((run.len() as u32).to_be_bytes());
            if first {
                body.extend(data_offset.to_be_bytes());
            }
            run.iter().for_each(|size| body.extend(size.to_be_bytes()));
            truns.push(boxed(b"trun", &body));
        }
        let tfhd = boxed(b"tfhd", &[&[0u8, 2, 0, 8][..], &1u32.to_be_bytes(), &20u32.to_be_bytes()].concat());
        let senc = boxed(b"senc", &[&[0u8, 0, 0, 2][..], &senc_body].concat());
        let saiz = full(b"saiz", &[8, 0, 0, 0, sizes.len() as u8]);
        let saio = full(b"saio", &[0, 0, 0, 1, 0, 0, 0, 0]);
        let sbgp = full(
            b"sbgp",
            &[b"seig".as_slice(), &1u32.to_be_bytes(), &(sizes.len() as u32).to_be_bytes(), &1u32.to_be_bytes()].concat(),
        );
        let sgpd = full(b"sgpd", &[b"seig".as_slice(), &1u32.to_be_bytes(), &1u32.to_be_bytes(), &1u32.to_be_bytes()].concat());
        let traf = boxed(b"traf", &[tfhd, senc, saiz, saio, sbgp, sgpd, truns.concat()].concat());
        boxed(b"moof", &[full(b"mfhd", &1u32.to_be_bytes()), traf].concat())
    };
    let moof_len = build(0).len();
    let moof = build(moof_len as u32 + 8);
    Fragment { bytes: [moof, boxed(b"mdat", &payload)].concat(), moof_len, sizes, payload }
}

/// Fake video KD: the clear AVCC sample is not the same length as the protected one.
fn kd_clear(sample: &[u8]) -> Result<Vec<u8>, String> {
    let clear_len = match sample.len() {
        45 => 46,
        120 => 118,
        900 => 901,
        1300 => 1298,
        n => return Err(format!("unexpected protected sample of {n} bytes")),
    };
    let mut clear = Vec::with_capacity(clear_len);
    for i in 0..clear_len {
        clear.push(sample[i % sample.len()] ^ 0xA5);
    }
    Ok(clear)
}

fn expected_payload(fragment: &Fragment, clear_sizes: &[u32]) -> Vec<u8> {
    let mut out = Vec::new();
    let mut at = 0usize;
    for (&size, &clear_size) in fragment.sizes.iter().zip(clear_sizes) {
        let sample = &fragment.payload[at..at + size as usize];
        for i in 0..clear_size as usize {
            out.push(sample[i % sample.len()] ^ 0xA5);
        }
        at += size as usize;
    }
    out
}

fn styp_len(segment: &[u8]) -> usize {
    u32::from_be_bytes(segment[..4].try_into().unwrap()) as usize
}

fn moof_at(fmp4: &[u8]) -> usize {
    fmp4.windows(4).position(|w| w == b"moof").expect("moof box") - 4
}

#[test]
fn variable_clear_of_a_video_segment_repoints_every_run_at_the_rebuilt_mdat() {
    let init = parse_init(INIT).expect("video init");
    assert!(init.video);
    assert_eq!(init.per_sample_iv_size, 0, "cbcs with a constant IV");
    let styp = boxed(b"styp", b"msdh\0\0\0\0");
    let fragment = fragment(&[&[45, 120], &[900, 1300]]);
    let segment = [styp.clone(), fragment.bytes.clone()].concat();
    let clear_sizes = [46u32, 118, 901, 1298];

    let clear = clear_segment_video_variable(&segment, &init, &mut kd_clear).expect("variable clear");
    // moof unchanged in size; mdat grew by (+1-2+1-2) = -2 bytes.
    assert_eq!(clear.len(), segment.len() - 2);
    let styp_len = styp_len(&clear);
    assert_eq!(styp_len, styp.len());
    assert_eq!(&clear[..styp_len], &styp[..]);

    // Every sample, in trun order, sits back-to-back at the run's rewritten data_offset.
    let parsed = parse_fragment(&clear[styp_len..], &init).expect("clear fragment parses");
    assert_eq!(parsed.samples.len(), 4);
    let mut at = fragment.moof_len + 8;
    for (sample, &size) in parsed.samples.iter().zip(&clear_sizes) {
        assert_eq!((sample.offset, sample.size), (at, size));
        assert_eq!(sample.duration, 20, "duration from the tfhd default");
        assert!(sample.subsamples.is_empty(), "senc blanked, so no subsample table");
        at += size as usize;
    }

    // The mdat holds the whole clear samples, in order, with nothing else in front of them.
    assert_eq!(&clear[styp_len + fragment.moof_len + 8..], &expected_payload(&fragment, &clear_sizes)[..]);
    // The moof kept its length and every encryption box in it is now a `free` box.
    let moof = &clear[styp_len..styp_len + fragment.moof_len];
    for needle in [&b"senc"[..], b"saiz", b"saio", b"sbgp", b"sgpd"] {
        assert!(!moof.windows(4).any(|w| w == needle), "{:?} survived", std::str::from_utf8(needle));
    }
    assert_eq!(moof.len(), fragment.moof_len);

    // Clear init + clear segment is a single well-formed fMP4, the way the player reads it.
    let clear_init_bytes = clear_init(INIT).expect("clear video init");
    let fmp4 = [clear_init_bytes.clone(), clear.clone()].concat();
    let clear_init_parsed: InitSegment = parse_init(&fmp4).expect("clear init parses");
    assert_eq!(&clear_init_parsed.codec, b"avc1");
    let tail = &fmp4[moof_at(&fmp4)..];
    let from_file = parse_fragment(tail, &clear_init_parsed).expect("assembled fragment parses");
    assert_eq!(from_file.samples.iter().map(|s| s.size).collect::<Vec<_>>(), clear_sizes.to_vec());
}

#[test]
fn variable_clear_refuses_a_decryptor_error_and_a_truncated_segment() {
    let init = parse_init(INIT).expect("video init");
    let fragment = fragment(&[&[45, 120], &[900, 1300]]);
    let result = clear_segment_video_variable(&fragment.bytes, &init, &mut |_: &[u8]| Err("kd said no".to_string()));
    assert!(matches!(result, Err(ClearError::Decrypt(message)) if message == "kd said no"));

    // A moof with no mdat is rejected, not silently passed through.
    let mut cut = fragment.bytes.clone();
    cut.truncate(fragment.moof_len - 4);
    assert!(clear_segment_video_variable(&cut, &init, &mut kd_clear).is_err());
}
