package app.rommsync.romm

/** RetroArch's cores, by the names it gives their folders when it sorts saves by core. */
internal object RetroArchCores {
    /**
     * Those that keep a game's save in a file named after it. Left out are the ones named like a PC
     * emulator with saves of its own kind (Dolphin, PPSSPP, DuckStation, Citra): RomM's could be from that.
     */
    private val names = """
        mGBA|gpSP|VBA-M|VBA Next|Beetle GBA|Meteor|TempGBA|SkyEmu
        Gambatte|SameBoy|Gearboy|TGB Dual|DoubleCherryGB|fixGB|Emux GB
        Snes9x|Snes9x 2002|Snes9x 2005|Snes9x 2005 Plus|Snes9x 2010|ChimeraSNES|Beetle Supafaust|Beetle bsnes|Mesen-S
        bsnes|bsnes-jg|bsnes-hd beta|bsnes C++98 (v085)|bsnes 2014 Accuracy|bsnes 2014 Balanced|bsnes 2014 Performance
        bsnes-mercury Accuracy|bsnes-mercury Balanced|bsnes-mercury Performance|nSide (Super Famicom Accuracy)|nSide (Super Famicom Balanced)
        Nestopia|FCEUmm|Mesen|QuickNES|bnes|fixNES|Emux NES
        Mupen64Plus-Next|ParaLLEl N64|mupen64plus_next_gles2|mupen64plus_next_gles3
        melonDS|melonDS DS|DeSmuME|DeSmuME 2015|NooDS|Beetle VB|PokeMini
        Genesis Plus GX|Genesis Plus GX Wide|PicoDrive|BlastEm|ClownMDEmu|Gearsystem|SMS Plus GX|Emux SMS
        Beetle Saturn|Kronos|YabaSanshiro|Yabause|Flycast|Flycast GLES2
        Beetle PSX|Beetle PSX HW|PCSX-ReARMed|PCSX ReARMed [NEON]|PCSX ReARMed [Interpreter]|PCSX1|SwanStation|Rustation
        Beetle PCE|Beetle PCE Fast|Beetle SuperGrafx|Beetle PC-FX|Geargrafx
        Beetle NeoPop|RACE|NeoCD|Geolith|FinalBurn Neo|FB Alpha|FB Alpha 2012|FB Alpha 2012 Neo Geo
        Beetle WonderSwan|Beetle Lynx|Handy|Holani|Gearlynx|ProSystem|Virtual Jaguar|Opera|Potator
    """.lines().flatMap { it.trim().split('|') }.filter { it.isNotEmpty() }.toSet()

    /** By the exact name: RomM tells emulators apart by it, so "mgba" (its web player's) isn't "mGBA". */
    operator fun contains(emulator: String?): Boolean = emulator in names
}
