//! Builds libghostty-vt and the shared terminal C ABI for the SSH demo. Unlike
//! `hosts/android/build.rs`, this links no kernel, SQLite or Venus decoder, and it builds only
//! the terminal subset of `vt.c`.

use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

const GHOSTTY: &str = "libghostty-vt-1.0.0";

fn main() {
    println!("cargo:rerun-if-changed=../android/src/vt.c");
    println!("cargo:rerun-if-env-changed=APPINE_GHOSTTY_SRC");
    println!("cargo:rerun-if-env-changed=ZIG");
    if env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("android") {
        return;
    }

    let manifest = PathBuf::from(env::var_os("CARGO_MANIFEST_DIR").unwrap());
    let src = env::var_os("APPINE_GHOSTTY_SRC").map_or_else(
        || manifest.join("../../target/ghostty").join(GHOSTTY),
        PathBuf::from,
    );
    assert!(
        src.join("build.zig").is_file(),
        "no libghostty-vt source at {}: run scripts/fetch-ghostty",
        src.display()
    );
    let mut deps = src.clone().into_os_string();
    deps.push("-deps");
    let deps = PathBuf::from(deps);
    assert!(
        deps.is_dir(),
        "no libghostty-vt packages at {}: run scripts/fetch-ghostty",
        deps.display()
    );
    println!(
        "cargo:rerun-if-changed={}",
        src.join("LIB_VERSION").display()
    );
    println!(
        "cargo:rerun-if-changed={}",
        src.join("build.zig.zon").display()
    );

    let target = match env::var("CARGO_CFG_TARGET_ARCH").as_deref() {
        Ok("aarch64") => "aarch64-linux-android",
        other => panic!("libghostty-vt: unsupported Android architecture {other:?}"),
    };
    let prefix = PathBuf::from(env::var_os("OUT_DIR").unwrap()).join("ghostty");
    let zig = env::var_os("ZIG").unwrap_or_else(|| "zig".into());
    let mut cmd = Command::new(&zig);
    cmd.current_dir(&src)
        .args([
            "build",
            "-Demit-lib-vt",
            "-Dcpu=baseline",
            "-Doptimize=ReleaseFast",
        ])
        .arg(format!("-Dtarget={target}"))
        .arg("--system")
        .arg(&deps)
        .arg("--prefix")
        .arg(&prefix)
        .env("ZIG_GLOBAL_CACHE_DIR", src.join(".zig-global-cache"))
        .env_remove("GIT_DIR")
        .env_remove("GIT_WORK_TREE");
    if let Some(ceiling) = fs::canonicalize(&src)
        .ok()
        .and_then(|p| p.parent().map(Path::to_path_buf))
    {
        cmd.env("GIT_CEILING_DIRECTORIES", ceiling);
    }
    let status = cmd
        .status()
        .unwrap_or_else(|e| panic!("cannot run {}: {e}", zig.to_string_lossy()));
    assert!(
        status.success(),
        "zig build of libghostty-vt failed: {status}"
    );

    cc::Build::new()
        .file(manifest.join("../android/src/vt.c"))
        .include(prefix.join("include"))
        .include(wuffs(&src, &deps))
        .std("c11")
        .warnings(true)
        .extra_warnings(true)
        .compile("appine_vt");
    println!(
        "cargo:rustc-link-search=native={}",
        prefix.join("lib").display()
    );
    println!("cargo:rustc-link-lib=static=ghostty-vt");
}

fn wuffs(src: &Path, deps: &Path) -> PathBuf {
    let zon = src.join("pkg/wuffs/build.zig.zon");
    let text =
        fs::read_to_string(&zon).unwrap_or_else(|e| panic!("cannot read {}: {e}", zon.display()));
    let hash = text
        .split_once(".wuffs = .{")
        .and_then(|(_, dependency)| dependency.split_once(".hash = \""))
        .and_then(|(_, rest)| rest.split_once('"'))
        .map(|(hash, _)| hash)
        .unwrap_or_else(|| panic!("no Wuffs package hash in {}", zon.display()));
    let dir = deps.join(hash).join("release/c");
    assert!(
        dir.join("wuffs-v0.4.c").is_file(),
        "no Wuffs at {}: run scripts/fetch-ghostty",
        dir.display()
    );
    dir
}
