/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.emulator

/** Consoles the built-in emulator can play, and the libretro core behind each. */
enum class GameSystem(
    val label: String,
    private val core: String,
    val extensions: Set<String>,
    /** The left stick is a real stick there; elsewhere it acts as the D-pad. */
    val analog: Boolean = false,
    /** Games consist of large or several files. */
    val disc: Boolean = false,
    val options: Map<String, String> = emptyMap(),
) {
    NES("NES", "fceumm", setOf("nes", "unf", "unif", "fds")),
    SNES("Super Nintendo", "mednafen_supafaust", setOf("sfc", "smc", "swc", "fig")),
    N64(
        "Nintendo 64", "mupen64plus_next_gles3", setOf("n64", "z64", "v64"), analog = true,
        options = mapOf("mupen64plus-43screensize" to "640x480", "mupen64plus-cpucore" to "dynamic_recompiler"),
    ),
    GB("Game Boy", "gambatte", setOf("gb", "gbc", "dmg")),
    GBA("Game Boy Advance", "mgba", setOf("gba")),
    SEGA("Mega Drive / Master System", "blastem", setOf("md", "gen", "smd", "sms", "gg", "32x")),
    PSX("PlayStation", "pcsx_rearmed", setOf("cue", "chd", "pbp"), disc = true),
    PCE("PC Engine", "mednafen_pce_fast", setOf("pce")),
    ATARI("Atari 2600", "stella", setOf("a26"));

    val library get() = "lib${core}_libretro_android.so"

    companion object {
        fun of(fileName: String): GameSystem? {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { ext in it.extensions }
        }
    }
}

/** "Game (Europe) (Rev 1).sfc" reads better as "Game". */
fun gameTitle(fileName: String): String {
    val base = fileName.substringBeforeLast('.')
    return base.replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "").replace('_', ' ').trim().ifEmpty { base }
}

/** The track files a .cue sheet names, without any folders. */
fun cueTracks(cue: String): List<String> =
    Regex("""(?im)^\s*FILE\s+(?:"([^"]+)"|(\S+))""").findAll(cue)
        .map { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.substringAfterLast('/').substringAfterLast('\\') }
        .distinct().toList()
