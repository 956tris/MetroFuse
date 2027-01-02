package com.metrolist.desktop.nativeimage

import com.metrolist.desktop.window.jna.User32Extend
import com.metrolist.desktop.window.jna.structure.MENUITEMINFO
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.COM.COMUtils
import com.sun.jna.platform.win32.Ole32
import org.bytedeco.ffmpeg.global.avutil
import org.jetbrains.skia.FontMgr
import java.awt.GraphicsEnvironment
import javax.sound.sampled.AudioSystem

internal fun nativeBackendSmoke() {
    // The packaged executable must pass the same platform gate as the app, including the Windows build check.
    check(isDesktopPlatformSupported()) { "Desktop platform check rejected this system, Windows build $windowsBuildNumber" }
    serializationSmoke()
    val resources = "composeResources/com.metrolist.shared.generated.resources/files"
    for (file in listOf(
        "mix/beats.mbm",
        "licenses/beatweave/NOTICE.md",
        "licenses/beatweave/LICENSE",
        "licenses/beatweave/licenses/beat-this-MIT.txt",
    )) {
        checkNotNull(Thread.currentThread().contextClassLoader.getResource("$resources/$file")) { "Missing Mix resource: $file" }
    }
    check(GraphicsEnvironment.getLocalGraphicsEnvironment().allFonts.isNotEmpty())
    check(FontMgr.default.familiesCount > 0)
    AudioSystem.getMixerInfo()
    check(avutil.av_version_info().string.isNotBlank())
    if (System.getProperty("os.name").startsWith("Windows")) {
        checkNotNull(User32Extend.instance).GetSystemMetrics(0)
        check(MENUITEMINFO().size() > 0)
        val result = Ole32.INSTANCE.CoInitializeEx(Pointer.NULL, Ole32.COINIT_MULTITHREADED)
        COMUtils.checkRC(result)
        Ole32.INSTANCE.CoUninitialize()
    }
    println("[NativeBackendSmoke] passed")
}
