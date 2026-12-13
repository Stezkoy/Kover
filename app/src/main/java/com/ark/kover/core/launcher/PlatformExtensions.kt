package com.ark.kover.core.launcher

import java.io.File

/**
 * Per-platform ROM extensions.
 *
 * Without this filter a platform folder shows saves, configs, text files and
 * disc-track .bin files as separate games. The lists are based on the emulator
 * file lists from CocoonFE (the android YAML files), with ES-DE folder aliases added.
 */
object PlatformExtensions {

    private val aliases = mapOf(
        "md" to "genesis",
        "megadrive" to "genesis",
        "ngc" to "gc",
        "ps1" to "psx",
        "psx" to "psx",
        "pcengine" to "tg16",
        "pce" to "tg16",
        "pcenginecd" to "tg-cd",
        "pccd" to "tg-cd",
        "sat" to "saturn",
        "dc" to "dreamcast",
        "sms" to "mastersystem",
        "gg" to "gamegear",
        "3ds" to "n3ds",
        "ds" to "nds",
        "famicom" to "nes",
        "sfc" to "snes",
        "arcade" to "mame",
        "fbneo" to "mame",
        "sega32x" to "genesis",
        "segacd" to "genesis",
    )

    private val extensions = mapOf(
        "3do" to setOf("iso", "cue", "bin", "chd", "zip"),
        "amiga" to setOf("adf", "adz", "dms", "ipf", "hdf", "lha", "lzx", "iso", "cue", "bin", "zip"),
        "atari2600" to setOf("a26", "bin"),
        "atari5200" to setOf("a52", "bin", "rom", "zip"),
        "atari7800" to setOf("a78", "bin", "rom", "zip"),
        "atarijaguar" to setOf("j64", "jag", "bin", "rom", "abs", "cof", "prg", "zip"),
        "atarilynx" to setOf("lnx", "lyx", "o", "zip"),
        "c64" to setOf(
            "bin", "crt", "d64", "d6z", "d71", "d7z", "d80", "d81", "d82", "d8z",
            "g41", "g4z", "g64", "g6z", "gz", "lnx", "p00", "prg", "t64", "tap",
            "x64", "x6z", "zip",
        ),
        "colecovision" to setOf("col", "bin", "rom", "zip"),
        "cps1" to setOf("zip"),
        "cps2" to setOf("zip"),
        "cps3" to setOf("zip"),
        "dos" to setOf("zip", "iso", "img", "cue", "bin", "exe", "com"),
        "dreamcast" to setOf("7z", "bin", "cdi", "chd", "cue", "elf", "gdi", "lst", "m3u", "zip"),
        "fbneo" to setOf("7z", "ccd", "cue", "iso", "zip"),
        "fds" to setOf("bin", "fds", "nes", "nsf", "qd", "rom", "unf", "unif"),
        "gamegear" to setOf("bin", "bms", "col", "gg", "rom", "sg", "sms", "zip"),
        "gb" to setOf("7z", "bin", "cgb", "dmg", "gb", "gbc", "gbs", "rom", "sgb", "zip"),
        "gba" to setOf("7z", "agb", "bin", "cgb", "dmg", "gb", "gba", "gbc", "gbz", "sgb", "zip"),
        "gbc" to setOf("7z", "bin", "cgb", "dmg", "gb", "gbc", "gbs", "rom", "sgb", "zip"),
        "gc" to setOf(
            "cdf", "ciso", "dff", "dol", "elf", "gcm", "gcz", "gz", "iso", "m3u",
            "rvz", "tgc", "wad", "wbfs",
        ),
        "genesis" to setOf(
            "32x", "68k", "bin", "bms", "chd", "cue", "gen", "gg", "iso", "m3u",
            "md", "mdx", "pco", "sg", "sgd", "smd", "sms", "zip",
        ),
        "intellivision" to setOf("int", "bin", "rom", "zip"),
        "mame" to setOf("7z", "chd", "cmd", "zip"),
        "mastersystem" to setOf(
            "32x", "68k", "bin", "bms", "chd", "cue", "gen", "gg", "iso", "m3u",
            "md", "mdx", "pco", "sg", "sgd", "smd", "sms", "zip",
        ),
        "msx" to setOf("cas", "col", "dsk", "fdi", "m3u", "mx1", "mx2", "ri", "rom", "sc", "sg"),
        "n3ds" to setOf(
            "3ds", "3dsx", "app", "axf", "bcci", "bcia", "bcxi", "cci", "cia", "cxi",
            "elf", "m3u", "z3dsx", "zcci", "zcia", "zcxi",
        ),
        "n64" to setOf("7z", "bin", "n64", "ndd", "u1", "v64", "z64", "zip"),
        "nds" to setOf("7z", "bin", "ids", "nds", "rar", "srl", "zip"),
        "neogeo" to setOf("7z", "iso", "zip"),
        "neogeocd" to setOf("cue", "chd", "iso", "bin"),
        "nes" to setOf("bin", "fds", "nes", "nsf", "qd", "rom", "unf", "unif", "zip"),
        "ngp" to setOf("7z", "ngc", "ngp", "zip"),
        "ngpc" to setOf("7z", "ngc", "ngp", "zip"),
        "pico8" to setOf("p8", "png"),
        "ports" to setOf("port"),
        "ps2" to setOf("bin", "chd", "ciso", "cso", "gz", "img", "iso", "mdf"),
        "ps3" to setOf("bin", "chd", "cso", "cue", "dump", "elf", "gz", "img", "iso", "mdf", "nrg", "ps3folder", "zso"),
        "psp" to setOf("chd", "cso", "elf", "iso", "pbp", "prx"),
        "pspminis" to setOf("chd", "cso", "elf", "iso", "pbp", "prx"),
        "psvita" to setOf("dpt"),
        "psx" to setOf("bin", "chd", "cue", "ecm", "exe", "img", "iso", "m3u", "mds", "pbp", "psexe", "psf"),
        "saturn" to setOf("bin", "ccd", "chd", "cue", "iso", "m3u", "mds", "toc", "zip"),
        "scummvm" to setOf("dpt"),
        "snes" to setOf("7z", "bs", "bsx", "dx2", "fig", "gb", "gbc", "gd3", "gd7", "rom", "sfc", "smc", "st", "swc", "zip"),
        "switch" to setOf("nca", "nro", "nso", "nsp", "nsz", "xci", "xcz"),
        "tg-cd" to setOf("ccd", "chd", "cue", "m3u", "pce", "sgx", "toc"),
        "tg16" to setOf("ccd", "chd", "cue", "m3u", "pce", "sgx", "toc"),
        "vectrex" to setOf("vec", "bin", "rom", "zip"),
        "virtualboy" to setOf("vb", "zip"),
        "wii" to setOf("ciso", "dff", "dol", "elf", "gcm", "gcz", "gz", "iso", "m3u", "rvz", "tgc", "wad", "wbfs"),
        "wiiu" to setOf("rpx", "wua", "wux"),
        "wonderswan" to setOf("7z", "pc2", "ws", "wsc", "zip"),
        "wonderswancolor" to setOf("7z", "pc2", "ws", "wsc", "zip"),
        "xbox" to setOf("dotno", "iso", "xboe", "xiso"),
        "xbox360" to setOf("bin", "god", "iso", "xbla", "xex", "xiso", "zar"),
        "zxspectrum" to setOf("tap", "tzx", "z80", "sna", "szx", "trd", "dsk", "zip"),
    )

    private val fallbackExcluded = setOf(
        "txt", "log", "md", "json", "xml", "csv", "sav", "srm", "state", "st", "rtc",
        "cfg", "ini", "bak", "tmp", "db", "sqlite", "db-journal", "dat",
        "mp3", "wav", "ogg", "flac", "m4a", "mp4", "avi", "mkv", "mov", "webm",
        "html", "htm", "js", "css", "pdf", "doc", "docx",
        "png", "jpg", "jpeg", "webp", "gif", "bmp",
    )

    private val discDescriptors = setOf("cue", "gdi", "m3u", "ccd", "chd")

    fun isRom(system: String, file: File): Boolean {
        if (!file.isFile) return false
        val ext = file.extension.lowercase()
        if (ext.isBlank()) return false
        val key = aliases[system.lowercase()] ?: system.lowercase()
        val allowed = extensions[key]
        if (allowed != null) {
            if (ext !in allowed) return false
        } else if (ext in fallbackExcluded) {
            return false
        }
        // A .bin track is not a separate game when a cue/gdi/m3u/chd sits next to it.
        if (ext == "bin" && hasDiscDescriptor(file)) return false
        return true
    }

    private fun hasDiscDescriptor(file: File): Boolean {
        val base = file.nameWithoutExtension
        val parent = file.parentFile ?: return false
        return parent.listFiles { candidate ->
            candidate.isFile &&
                candidate.extension.lowercase() in discDescriptors &&
                candidate.nameWithoutExtension.equals(base, ignoreCase = true)
        }?.isNotEmpty() == true
    }
}
