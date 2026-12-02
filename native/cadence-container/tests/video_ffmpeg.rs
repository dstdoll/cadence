//! Decodifica con ffmpeg el resultado de `clear_segment_video_variable` cuando las muestras
//! claras no miden lo mismo que las protegidas.
//!
//! No hay captura de red: ffmpeg genera localmente un fragmento H.264 real (yuv420p, 4 cuadros),
//! se reenvuelve como un segmento "protegido" en el que cada muestra lleva un byte de mas, y el
//! KD falso lo quita. El segmento limpiado, junto al init claro, tiene que decodificar entero y
//! sin quejas. El caso estatico (init real de Apple + segmento sintetico) esta en
//! `video_variable.rs`; aqui lo que se comprueba es que las muestras reconstruidas son H.264
//! valido tras mover los offsets.
use std::process::Command;

use cadence_container::{clear_segment_video_variable, parse_fragment, parse_init};

fn log_tool_output(bytes: &[u8]) {
    eprintln!("{}", String::from_utf8_lossy(bytes).trim());
}

fn boxed(kind: &[u8; 4], body: &[u8]) -> Vec<u8> {
    let mut out = ((body.len() + 8) as u32).to_be_bytes().to_vec();
    out.extend_from_slice(kind);
    out.extend_from_slice(body);
    out
}

fn full(kind: &[u8; 4], rest: &[u8]) -> Vec<u8> {
    boxed(kind, &[&[0u8; 4][..], rest].concat())
}

/// Top-level boxes as `(kind, start, end)`.
fn top(data: &[u8]) -> Vec<([u8; 4], usize, usize)> {
    let mut out = Vec::new();
    let mut at = 0usize;
    while at + 8 <= data.len() {
        let size = u32::from_be_bytes(data[at..at + 4].try_into().unwrap()) as usize;
        let kind: [u8; 4] = data[at + 4..at + 8].try_into().unwrap();
        if size < 8 || size > data.len() - at {
            break;
        }
        out.push((kind, at, at + size));
        at += size;
    }
    out
}

#[test]
fn ffmpeg_decodes_the_variable_clear() {
    let dir = std::env::temp_dir().join(format!("cadence-video-ffmpeg-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    let src = dir.join("src.mp4");
    let status = Command::new("ffmpeg")
        .args(["-v", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=128x96:rate=30", "-frames:v", "4", "-c:v", "libx264", "-profile:v", "baseline", "-pix_fmt", "yuv420p", "-movflags", "empty_moov+default_base_moof+frag_keyframe", "-f", "mp4"])
        .arg(&src)
        .status()
        .expect("ffmpeg disponible (codifica H.264)");
    assert!(status.success(), "ffmpeg no pudo codificar el fragmento de prueba");
    let file = std::fs::read(&src).unwrap();
    let boxes = top(&file);
    let moof = boxes.iter().find(|(kind, _, _)| kind == b"moof").unwrap();
    let mdat = boxes.iter().find(|(kind, _, _)| kind == b"mdat").unwrap();
    let init_bytes = &file[..moof.1];
    let segment = &file[moof.1..mdat.2];
    let init = parse_init(init_bytes).expect("ffmpeg init");
    assert!(init.video);
    let clear_fragment = parse_fragment(segment, &init).expect("ffmpeg fragment");
    let durations: Vec<u32> = clear_fragment.samples.iter().map(|s| s.duration).collect();
    let clear_samples: Vec<&[u8]> = clear_fragment
        .samples
        .iter()
        .map(|s| &segment[s.offset..s.offset + s.size as usize])
        .collect();
    let protected_payload: Vec<u8> = clear_samples.iter().flat_map(|sample| sample.iter().copied().chain([0xEE])).collect();
    let protected_sizes: Vec<u32> = clear_samples.iter().map(|sample| sample.len() as u32 + 1).collect();
    let build = |data_offset: u32| -> Vec<u8> {
        let mut trun_body = vec![0, 0, 2, 1];
        trun_body.extend((protected_sizes.len() as u32).to_be_bytes());
        trun_body.extend(data_offset.to_be_bytes());
        protected_sizes.iter().for_each(|size| trun_body.extend(size.to_be_bytes()));
        let trun = boxed(b"trun", &trun_body);
        let tfhd = boxed(b"tfhd", &[&[0u8, 2, 0, 8][..], &1u32.to_be_bytes(), &durations[0].to_be_bytes()].concat());
        let senc_body = {
            let mut body = (protected_sizes.len() as u32).to_be_bytes().to_vec();
            for size in &protected_sizes {
                body.extend(1u16.to_be_bytes());
                body.extend(0u16.to_be_bytes());
                body.extend(size.to_be_bytes());
            }
            body
        };
        let senc = boxed(b"senc", &[&[0u8, 0, 0, 2][..], &senc_body].concat());
        let saiz = full(b"saiz", &[8, 0, 0, 0, protected_sizes.len() as u8]);
        let traf = boxed(b"traf", &[tfhd, senc, saiz, trun].concat());
        boxed(b"moof", &[full(b"mfhd", &1u32.to_be_bytes()), traf].concat())
    };
    let moof_len = build(0).len();
    let protected = [build(moof_len as u32 + 8), boxed(b"mdat", &protected_payload)].concat();

    let clear = clear_segment_video_variable(&protected, &init, &mut |sample: &[u8]| {
        assert_eq!(sample.last(), Some(&0xEE), "whole protected sample handed to the KD");
        Ok(sample[..sample.len() - 1].to_vec())
    })
    .expect("variable clear");

    let parsed = parse_fragment(&clear, &init).expect("clear parses");
    let sizes: Vec<u32> = parsed.samples.iter().map(|s| s.size).collect();
    assert_eq!(sizes, clear_samples.iter().map(|s| s.len() as u32).collect::<Vec<_>>());
    for (sample, original) in parsed.samples.iter().zip(&clear_samples) {
        assert_eq!(&clear[sample.offset..sample.offset + sample.size as usize], *original);
    }

    let out = dir.join("clear.mp4");
    std::fs::write(&out, [init_bytes, &clear].concat()).unwrap();
    let probe = Command::new("ffmpeg").args(["-v", "error", "-i"]).arg(&out).args(["-f", "null", "-"]).output().expect("ffmpeg decodifica");
    log_tool_output(&probe.stderr);
    assert!(probe.status.success(), "ffmpeg no pudo abrir el fMP4 limpiado");
    assert!(probe.stderr.is_empty(), "ffmpeg complained: {}", String::from_utf8_lossy(&probe.stderr));
    let frames = Command::new("ffprobe")
        .args(["-v", "error", "-count_frames", "-select_streams", "v:0", "-show_entries", "stream=nb_read_frames", "-of", "default=nw=1:nk=1"])
        .arg(&out)
        .output()
        .expect("ffprobe runs");
    log_tool_output(&frames.stdout);
    assert_eq!(String::from_utf8_lossy(&frames.stdout).trim(), "4");
    std::fs::remove_dir_all(&dir).ok();
}
