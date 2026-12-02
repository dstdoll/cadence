//! Un init real de video de Apple: `encv` + sinf/frma + avcC. El parser debe reconocerlo y el
//! limpiador dejarlo como un `avc1` claro, sin pssh ni sinf.
use cadence_container::parse_init;
use cadence_container::clear_init;

const INIT: &[u8] = include_bytes!("data/video_init.mp4");

#[test]
fn el_init_de_video_se_reconoce() {
    let seg = parse_init(INIT).expect("init de video");
    assert!(seg.video);
    assert_eq!(&seg.codec, b"avc1");
    assert!(seg.cookie.len() > 4, "avcC presente");
    assert_eq!(seg.channels, 0);
}

#[test]
fn el_init_de_video_queda_claro_y_sin_pssh() {
    let seg = parse_init(INIT).expect("init de video");
    assert!(seg.video);
    let clear = clear_init(INIT).expect("clear video init");
    let hay_encv = clear.windows(4).any(|w| w == b"encv");
    let hay_sinf = clear.windows(4).any(|w| w == b"sinf");
    let hay_pssh = clear.windows(4).any(|w| w == b"pssh");
    let hay_avc1 = clear.windows(4).any(|w| w == b"avc1");
    assert!(!hay_encv && !hay_sinf && !hay_pssh, "encv={hay_encv} sinf={hay_sinf} pssh={hay_pssh}");
    assert!(hay_avc1, "quedó como avc1");
    assert_eq!(&parse_init(&clear).expect("reparse").codec, b"avc1");
}
