package mihon.gradle.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.util.Base64

/**
 * ZulManga fork: launcher icon PNGs are stored as base64 text in app/icon/
 * (the GitHub connector used to push this fork cannot push binary files)
 * and decoded into a generated res directory.
 */
abstract class DecodeLauncherIconTask : DefaultTask() {

    @get:InputDirectory
    abstract val iconDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun action() {
        val targets = mapOf(
            "mdpi" to "mipmap-mdpi/ic_launcher.png",
            "hdpi" to "mipmap-hdpi/ic_launcher.png",
            "xhdpi" to "mipmap-xhdpi/ic_launcher.png",
            "xxhdpi" to "mipmap-xxhdpi/ic_launcher.png",
            "xxxhdpi" to "mipmap-xxxhdpi/ic_launcher.png",
            "foreground" to "mipmap-xxxhdpi/ic_launcher_photo.png",
        )
        targets.forEach { (name, target) ->
            val encoded = iconDir.get().file("$name.png.b64").asFile
                .readText()
                .replace("\\s".toRegex(), "")
            outputDir.get().file(target).asFile.apply {
                parentFile.mkdirs()
                writeBytes(Base64.getDecoder().decode(encoded))
            }
        }
    }
}
