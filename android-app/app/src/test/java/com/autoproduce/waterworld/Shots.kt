package com.autoproduce.waterworld

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.vision.FarmVision
import java.io.File

/** Loads real (half-resolution, like the phone capture) screenshots for vision tests. */
object Shots {
    object NoDev : com.autoproduce.waterworld.bot.Device {
        override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame = error("unused")
        override suspend fun tap(p: com.autoproduce.waterworld.core.PointF2, holdMs: Long) = false
        override suspend fun drag(points: List<com.autoproduce.waterworld.core.PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
    }

    fun frame(name: String): Frame {
        val url = javaClass.classLoader!!.getResource("shots/$name") ?: error("missing shot $name")
        val (w, h, px) = read(url.openStream())
        return Frame(w, h, px)
    }

    fun farmVision(): FarmVision {
        val f = File("src/main/assets/farm_anchor.png").takeIf { it.isFile } ?: File("app/src/main/assets/farm_anchor.png")
        val (w, h, px) = read(f.inputStream())
        return FarmVision(w, h, px)
    }

    /** javax.imageio via reflection: the unit-test compile classpath is android.jar, the runtime is a full JDK. */
    private fun read(input: java.io.InputStream): Triple<Int, Int, IntArray> = input.use {
        val img = Class.forName("javax.imageio.ImageIO").getMethod("read", java.io.InputStream::class.java).invoke(null, it)
        val cls = img.javaClass
        val w = cls.getMethod("getWidth").invoke(img) as Int
        val h = cls.getMethod("getHeight").invoke(img) as Int
        val px = IntArray(w * h)
        cls.getMethod("getRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java, Int::class.java, Int::class.java)
            .invoke(img, 0, 0, w, h, px, 0, w)
        Triple(w, h, px)
    }
}
