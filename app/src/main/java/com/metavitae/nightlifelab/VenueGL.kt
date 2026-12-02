package com.metavitae.nightlifelab

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import com.google.ar.core.Anchor
import com.google.ar.core.AugmentedImage
import com.google.ar.core.AugmentedImageDatabase
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.ImageInsufficientQualityException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The bar seen through the MC's camera (founder Dec 2 2026: "1 scan of the place with their respective Anchor/Image").
 * - ONE scan per venue. A picture that never moves (poster, painting) is photographed once; Google AR learns it and,
 *   every night after, seeing it again puts everything back where it was (Beerfly's photo marker, kept on the phone).
 * - Pinned relative to the picture: the lineup tower (at the MC's spot) and the bar's TVs. Nothing else: where the
 *   players sit is never known.
 * - The tower: one pixel block per game, the first competition at the bottom, THE BIG FINALE on top.
 * The page (console.html) gets where each block and TV is on screen ten times a second, and draws their labels.
 */
class VenueGL(private val a: Activity, private val toPage: (String, String) -> Unit) : GLSurfaceView.Renderer {
    val view = GLSurfaceView(a).apply {
        preserveEGLContextOnPause = true; setEGLContextClientVersion(2); setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        setRenderer(this@VenueGL); renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
    }
    var session: Session? = null; private set
    var failed: String? = null; private set
    private val dir = a.filesDir
    private val picFile = File(dir, "venue-picture.png")
    private val itemsFile = File(dir, "venue-items.json")

    // asks from the page (binder thread) handled on the GL thread
    @Volatile private var ask: String? = null
    fun picture() { ask = "picture" }
    fun placeTower() { ask = "tower" }
    fun addTv() { ask = "tv" }
    fun removeTv(id: Int) { ask = "rmtv:$id" }
    fun forget() { ask = "forget" }

    class Block(val id: String, val players: Int, val c: Int, val state: String)
    @Volatile var blocks: List<Block> = emptyList()
    fun setTower(json: JSONArray) {
        blocks = (0 until json.length()).map { json.getJSONObject(it) }.map { Block(it.getString("id"), it.optInt("players"), it.optInt("c"), it.optString("state")) }
    }

    // the venue
    private var venueAnchor: Anchor? = null              // where the picture is (upright), this session
    private var picState = if (picFile.exists()) "saved" else "none"   // none | learning | learned | saved
    private var seen = false
    private var seenFrames = 0
    private var towerRel: Pose? = null
    private class Tv(val id: Int, val name: String, val rel: Pose)
    private val tvs = ArrayList<Tv>()

    fun resume(): Boolean {
        if (session == null) {
            try {
                session = Session(a).also { s ->
                    val c = Config(s)
                    c.focusMode = Config.FocusMode.AUTO
                    c.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                    c.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    c.lightEstimationMode = Config.LightEstimationMode.DISABLED
                    loadItems()
                    if (picFile.exists()) BitmapFactory.decodeFile(picFile.path)?.let { bmp ->
                        try { c.augmentedImageDatabase = AugmentedImageDatabase(s).apply { addImage("venue", bmp) } }
                        catch (e: Exception) { Diary.note("venue picture could not be loaded: ${e.javaClass.simpleName}") }
                    }
                    s.configure(c)
                }
                Diary.note("Google AR started · venue picture ${if (picFile.exists()) "saved" else "none"} · tower ${towerRel != null} · TVs ${tvs.size}")
            } catch (e: Exception) { failed = e.javaClass.simpleName; Diary.note("Google AR failed: $failed"); return false }
        }
        try { session?.resume() } catch (e: Exception) { failed = e.javaClass.simpleName; Diary.note("Google AR failed to resume: $failed"); return false }
        // after leaving the app Google AR starts a new map: find the picture again before showing anything
        if (picState == "saved" || picState == "learned") { venueAnchor?.detach(); venueAnchor = null; seen = false; seenFrames = 0; if (picFile.exists()) picState = "saved" }
        view.onResume(); pushVenue()
        return true
    }
    fun pause() { view.onPause(); session?.pause() }
    fun close() { session?.close(); session = null }

    // ------------------------------------------------------------------ GL
    private var camTex = 0; private var camProg = 0; private var boxProg = 0
    private var w = 1; private var h = 1; private var geoSet = false
    private val quad = buf(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val camUv = buf(FloatArray(8))
    private val box = buf(cube())
    private val view4 = FloatArray(16); private val proj = FloatArray(16); private val vp = FloatArray(16)

    override fun onSurfaceCreated(gl: GL10?, cfg: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0); camTex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        camProg = program("attribute vec2 p; attribute vec2 t; varying vec2 v; void main(){ v=t; gl_Position=vec4(p,0.0,1.0); }",
            "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 v; uniform samplerExternalOES s; void main(){ gl_FragColor=vec4(texture2D(s,v).rgb,1.0); }")
        boxProg = program(BOX_V, BOX_F)
    }
    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height; geoSet = false; GLES20.glViewport(0, 0, width, height) }

    private var lastPush = 0L; private var lastVenuePush = 0L; private var planes = 0; private var tracking = false
    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        try {
            if (!geoSet) { @Suppress("DEPRECATION") s.setDisplayGeometry(a.windowManager.defaultDisplay.rotation, w, h); s.setCameraTextureName(camTex); geoSet = true }
            val frame = s.update()
            if (frame.hasDisplayGeometryChanged()) {
                quad.position(0); camUv.position(0)
                frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad, Coordinates2d.TEXTURE_NORMALIZED, camUv)
                quad.position(0); camUv.position(0)
            }
            if (frame.timestamp == 0L) return
            drawCamera()
            val cam = frame.camera
            val ok = cam.trackingState == TrackingState.TRACKING
            if (ok != tracking) { tracking = ok; Diary.note(if (ok) "tracking" else "tracking lost: ${cam.trackingFailureReason}"); pushVenue() }
            ask?.let { r -> ask = null; handle(r, s, frame, ok) }
            pictureStep(s, frame)
            if (!ok) return
            cam.getViewMatrix(view4, 0); cam.getProjectionMatrix(proj, 0, 0.05f, 60f); Matrix.multiplyMM(vp, 0, proj, 0, view4, 0)
            val now = SystemClock.uptimeMillis()
            if (now - lastVenuePush > 1000) {
                lastVenuePush = now
                val n = s.getAllTrackables(Plane::class.java).count { it.trackingState == TrackingState.TRACKING && it.subsumedBy == null }
                if (n != planes) { planes = n; pushVenue() }
            }
            val va = venueAnchor
            if (va != null && va.trackingState == TrackingState.TRACKING) {
                val vpose = va.pose
                val shots = JSONObject(); val bl = JSONArray(); val tl = JSONArray()
                towerRel?.let { drawTower(vpose.compose(it), bl, now) }
                for (t in tvs) drawTv(vpose.compose(t.rel), t, tl)
                if (now - lastPush > 100) { lastPush = now; shots.put("blocks", bl).put("tvs", tl); toPage("frame", shots.toString()) }
            } else if (now - lastPush > 300) { lastPush = now; toPage("frame", "{\"blocks\":[],\"tvs\":[]}") }
        } catch (e: Exception) { Diary.note("frame error: ${e.javaClass.simpleName} ${e.message}") }
    }

    private fun handle(r: String, s: Session, frame: Frame, ok: Boolean) {
        when {
            r == "picture" -> learnPicture(s, frame)
            r == "tower" -> { val p = aimPose(frame, horizontal = true) ?: return miss("tower"); towerRel = rel(p) ?: return; saveItems(); Diary.note("tower placed"); pushVenue() }
            r == "tv" -> {
                val p = aimPose(frame, horizontal = false) ?: return miss("tv")
                // the pin faces the MC's phone (only its turn about up)
                val e = frame.camera.pose; val yaw = atan2(e.tx() - p.tx(), e.tz() - p.tz())
                val face = Pose(p.translation, floatArrayOf(0f, sin(yaw / 2f), 0f, cos(yaw / 2f)))
                val id = (tvs.maxOfOrNull { it.id } ?: 0) + 1
                tvs.add(Tv(id, "TV $id", rel(face) ?: return)); saveItems(); Diary.note("TV $id pinned"); pushVenue()
            }
            r.startsWith("rmtv:") -> { val id = r.substring(5).toInt(); tvs.removeAll { it.id == id }; saveItems(); pushVenue() }
            r == "forget" -> {
                picFile.delete(); itemsFile.delete(); towerRel = null; tvs.clear(); venueAnchor?.detach(); venueAnchor = null
                picState = "none"; seen = false
                val c = s.config; c.augmentedImageDatabase = AugmentedImageDatabase(s); s.configure(c)
                Diary.note("venue forgotten: new scan"); pushVenue()
            }
        }
    }
    private fun miss(what: String) { Diary.note("$what: nothing found where the phone points"); toPage("miss", "\"$what\"") }

    /** where the phone's centre points: a surface Google AR measured (floor/counter for the tower, a wall for a TV),
     *  or for a TV with no wall found, 2.5 m ahead */
    private fun aimPose(frame: Frame, horizontal: Boolean): Pose? {
        val hits = frame.hitTest(w / 2f, h / 2f)
        val hit = hits.firstOrNull { val t = it.trackable
            t is Plane && t.isPoseInPolygon(it.hitPose) && (if (horizontal) t.type == Plane.Type.HORIZONTAL_UPWARD_FACING else true) } ?: hits.firstOrNull()
        if (hit != null) return hit.hitPose
        if (horizontal) return null
        val c = frame.camera.pose; val z = c.zAxis
        return Pose.makeTranslation(c.tx() - z[0] * 2.5f, c.ty() - z[1] * 2.5f, c.tz() - z[2] * 2.5f)
    }
    private fun rel(p: Pose): Pose? = venueAnchor?.pose?.inverse()?.compose(p)

    // ------------------------------------------------------------------ the venue picture
    private fun learnPicture(s: Session, frame: Frame) {
        val img = try { frame.acquireCameraImage() } catch (e: Exception) { Diary.note("picture: no camera image (${e.javaClass.simpleName})"); toPage("miss", "\"picture\""); return }
        val bmp: Bitmap
        try {
            val w0 = img.width; val h0 = img.height
            val side = (min(w0, h0) * 0.75f).toInt(); val x0 = (w0 - side) / 2; val y0 = (h0 - side) / 2
            val pl = img.planes[0]; val b = pl.buffer; val rs = pl.rowStride; val ps = pl.pixelStride
            val px = IntArray(side * side)
            for (y in 0 until side) for (x in 0 until side) {
                val v = b.get((y0 + y) * rs + (x0 + x) * ps).toInt() and 0xFF
                px[y * side + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
            bmp = Bitmap.createBitmap(px, side, side, Bitmap.Config.ARGB_8888)
        } finally { img.close() }
        try {
            val c = s.config; c.augmentedImageDatabase = AugmentedImageDatabase(s).apply { addImage("venue", bmp) }; s.configure(c)
            picFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            picState = "learning"; seenFrames = 0; seen = false; venueAnchor?.detach(); venueAnchor = null
            Diary.note("venue picture photographed (${bmp.width} px), learning it"); pushVenue()
        } catch (e: ImageInsufficientQualityException) {
            Diary.note("venue picture refused: not enough detail"); toPage("miss", "\"detail\"")
        } catch (e: Exception) { Diary.note("venue picture failed: ${e.javaClass.simpleName} ${e.message}"); toPage("miss", "\"picture\"") }
    }

    /** the picture seen steadily (12 frames in full tracking) = the venue is found; everything is placed from it */
    private fun pictureStep(s: Session, frame: Frame) {
        if (picState != "learning" && !(picState == "saved" && !seen)) return
        val im = frame.getUpdatedTrackables(AugmentedImage::class.java).firstOrNull {
            it.trackingState == TrackingState.TRACKING && it.trackingMethod == AugmentedImage.TrackingMethod.FULL_TRACKING }
        if (im == null) { seenFrames = 0; return }
        if (++seenFrames < 12) return
        val p = im.centerPose
        val xa = p.xAxis; val yaw = atan2(-xa[2], xa[0])          // kept upright: only the picture's turn is used
        venueAnchor?.detach(); venueAnchor = s.createAnchor(Pose(p.translation, floatArrayOf(0f, sin(yaw / 2f), 0f, cos(yaw / 2f))))
        Diary.note(if (picState == "learning") "venue picture learned (%.2f m wide)".format(im.extentX) else "venue found from its picture")
        picState = if (picState == "learning") "learned" else "saved"; seen = true
        pushVenue()
    }

    private fun pushVenue() {
        val o = JSONObject().put("tracking", tracking).put("planes", planes).put("picture", picState).put("seen", seen)
            .put("tower", towerRel != null).put("tvs", JSONArray().apply { tvs.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) } })
        toPage("venue", o.toString())
    }

    private fun saveItems() {
        val o = JSONObject()
        towerRel?.let { o.put("tower", poseJ(it)) }
        o.put("tvs", JSONArray().apply { tvs.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("pose", poseJ(it.rel))) } })
        itemsFile.writeText(o.toString())
    }
    private fun loadItems() {
        if (!itemsFile.exists()) return
        try {
            val o = JSONObject(itemsFile.readText())
            towerRel = o.optJSONArray("tower")?.let { jPose(it) }
            tvs.clear(); o.optJSONArray("tvs")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { tvs.add(Tv(it.getInt("id"), it.getString("name"), jPose(it.getJSONArray("pose")))) } }
        } catch (e: Exception) { Diary.note("venue items unreadable: ${e.javaClass.simpleName}") }
    }
    private fun poseJ(p: Pose) = JSONArray().apply { p.translation.forEach { put(it.toDouble()) }; p.rotationQuaternion.forEach { put(it.toDouble()) } }
    private fun jPose(a: JSONArray) = Pose(floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat()),
        floatArrayOf(a.getDouble(3).toFloat(), a.getDouble(4).toFloat(), a.getDouble(5).toFloat(), a.getDouble(6).toFloat()))

    // ------------------------------------------------------------------ drawing
    private val PAL = arrayOf(floatArrayOf(1f, .882f, .416f), floatArrayOf(.984f, .745f, .212f), floatArrayOf(.969f, .576f, .184f), floatArrayOf(.949f, .4f, .165f), floatArrayOf(.91f, .212f, .106f))
    private val m = FloatArray(16); private val mvp = FloatArray(16); private val tmp = FloatArray(16)

    private fun drawTower(base: Pose, out: JSONArray, now: Long) {
        GLES20.glEnable(GLES20.GL_DEPTH_TEST); GLES20.glUseProgram(boxProg)
        var y = 0f
        val list = blocks
        for ((i, b) in list.withIndex()) {
            val wide = 0.14f + 0.012f * min(b.players, 16)                 // more players = a wider block
            val tall = if (i == list.size - 1) 0.085f else 0.06f            // the big finale stands a little taller
            val col = PAL[b.c.coerceIn(0, 4)]
            val dim = if (b.state == "done") 0.45f else 1f
            val glow = if (b.state == "now") 0.5f + 0.5f * sin(now / 260f) else if (b.state == "next") 0.25f else 0f
            base.toMatrix(m, 0)
            Matrix.translateM(m, 0, 0f, y + tall / 2f, 0f); Matrix.scaleM(m, 0, wide, tall, 0.14f)
            drawBox(col, dim, glow, 0f)
            // the label's anchor: the block's right edge, middle
            screen(base.compose(Pose.makeTranslation(wide / 2f + 0.01f, y + tall / 2f, 0f)))?.let { out.put(JSONObject().put("id", b.id).put("x", it[0]).put("y", it[1]).put("vis", true)) }
                ?: out.put(JSONObject().put("id", b.id).put("x", 0).put("y", 0).put("vis", false))
            y += tall + 0.012f
        }
    }
    private fun drawTv(p: Pose, t: Tv, out: JSONArray) {
        GLES20.glEnable(GLES20.GL_DEPTH_TEST); GLES20.glUseProgram(boxProg)
        p.toMatrix(m, 0); Matrix.scaleM(m, 0, 0.5f, 0.06f, 0.02f)        // a pixel band at the TV
        drawBox(PAL[2], 1f, 0f, 1f)
        val s = screen(p.compose(Pose.makeTranslation(0f, 0.05f, 0f)))
        out.put(JSONObject().put("id", t.id).put("x", s?.get(0) ?: 0).put("y", s?.get(1) ?: 0).put("vis", s != null))
    }
    private fun drawBox(col: FloatArray, dim: Float, glow: Float, band: Float) {
        Matrix.multiplyMM(mvp, 0, vp, 0, m, 0)
        val pr = boxProg
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(pr, "uMVP"), 1, false, mvp, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(pr, "uColor"), col[0] * dim, col[1] * dim, col[2] * dim)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(pr, "uGlow"), glow)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(pr, "uBand"), band)
        val ap = GLES20.glGetAttribLocation(pr, "p"); val an = GLES20.glGetAttribLocation(pr, "n"); val au = GLES20.glGetAttribLocation(pr, "u")
        box.position(0); GLES20.glVertexAttribPointer(ap, 3, GLES20.GL_FLOAT, false, 32, box); GLES20.glEnableVertexAttribArray(ap)
        box.position(3); GLES20.glVertexAttribPointer(an, 3, GLES20.GL_FLOAT, false, 32, box); GLES20.glEnableVertexAttribArray(an)
        box.position(6); GLES20.glVertexAttribPointer(au, 2, GLES20.GL_FLOAT, false, 32, box); GLES20.glEnableVertexAttribArray(au)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 36)
    }
    /** a world point on screen in the page's units (CSS px), or null when behind the phone or off screen */
    private fun screen(p: Pose): FloatArray? {
        val v = floatArrayOf(p.tx(), p.ty(), p.tz(), 1f); val c = FloatArray(4); Matrix.multiplyMV(c, 0, vp, 0, v, 0)
        if (c[3] <= 0.05f) return null
        val x = (c[0] / c[3] + 1f) / 2f * w; val y = (1f - c[1] / c[3]) / 2f * h
        if (x < -w * 0.2f || x > w * 1.2f || y < -h * 0.2f || y > h * 1.2f) return null
        val d = a.resources.displayMetrics.density
        return floatArrayOf(x / d, y / d)
    }

    private fun drawCamera() {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST); GLES20.glDepthMask(false)
        GLES20.glUseProgram(camProg)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
        val ap = GLES20.glGetAttribLocation(camProg, "p"); val at = GLES20.glGetAttribLocation(camProg, "t")
        quad.position(0); GLES20.glVertexAttribPointer(ap, 2, GLES20.GL_FLOAT, false, 0, quad); GLES20.glEnableVertexAttribArray(ap)
        camUv.position(0); GLES20.glVertexAttribPointer(at, 2, GLES20.GL_FLOAT, false, 0, camUv); GLES20.glEnableVertexAttribArray(at)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDepthMask(true)
    }

    private fun program(vs: String, fs: String): Int {
        fun sh(t: Int, src: String) = GLES20.glCreateShader(t).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
            val ok = IntArray(1); GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0); if (ok[0] == 0) Diary.note("shader: " + GLES20.glGetShaderInfoLog(it)) }
        return GLES20.glCreateProgram().also { GLES20.glAttachShader(it, sh(GLES20.GL_VERTEX_SHADER, vs)); GLES20.glAttachShader(it, sh(GLES20.GL_FRAGMENT_SHADER, fs)); GLES20.glLinkProgram(it) }
    }

    companion object {
        private fun buf(a: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }
        /** a unit cube (-0.5..0.5 in x and z, 0..1 lifted by the caller's translate: here centred), 6 faces, x y z nx ny nz u v */
        private fun cube(): FloatArray {
            val out = ArrayList<Float>()
            val faces = arrayOf(
                floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, -1f), floatArrayOf(1f, 0f, 0f), floatArrayOf(-1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, -1f, 0f))
            for (n in faces) {
                // two axes across the face
                val u = if (n[1] != 0f) floatArrayOf(1f, 0f, 0f) else floatArrayOf(-n[2], 0f, n[0]).let { if (it.all { v -> v == 0f }) floatArrayOf(1f, 0f, 0f) else it }
                val v = floatArrayOf(n[1] * u[2] - n[2] * u[1], n[2] * u[0] - n[0] * u[2], n[0] * u[1] - n[1] * u[0])
                fun corner(su: Float, sv: Float) = floatArrayOf(n[0] * .5f + u[0] * su * .5f + v[0] * sv * .5f, n[1] * .5f + u[1] * su * .5f + v[1] * sv * .5f, n[2] * .5f + u[2] * su * .5f + v[2] * sv * .5f)
                val q = listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to -1f, 1f to 1f, -1f to 1f)
                for ((su, sv) in q) { corner(su, sv).forEach { out.add(it) }; n.forEach { out.add(it) }; out.add((su + 1f) / 2f); out.add((sv + 1f) / 2f) }
            }
            return out.toFloatArray()
        }
        const val BOX_V = """
attribute vec3 p; attribute vec3 n; attribute vec2 u; uniform mat4 uMVP; varying vec2 vUv; varying float vLight;
void main(){ vUv = u; vLight = 0.62 + 0.38 * max(n.y, 0.0) + 0.16 * abs(n.x); gl_Position = uMVP * vec4(p, 1.0); }"""
        // Pixel look on the blocks: an 8 x 8 grid of square cells, a stepped light-to-dark gradient, an ink pixel border.
        const val BOX_F = """
precision mediump float;
varying vec2 vUv; varying float vLight; uniform vec3 uColor; uniform float uGlow; uniform float uBand;
void main(){
  vec2 cell = floor(vUv * 8.0);
  vec3 c;
  if (uBand > 0.5) {
    float i = floor(vUv.x * 5.0);
    c = i < 1.0 ? vec3(1.0, 0.882, 0.416) : i < 2.0 ? vec3(0.984, 0.745, 0.212) : i < 3.0 ? vec3(0.969, 0.576, 0.184) : i < 4.0 ? vec3(0.949, 0.4, 0.165) : vec3(0.91, 0.212, 0.106);
  } else {
    c = uColor * (1.0 - 0.07 * floor((1.0 - vUv.y) * 4.0));
  }
  c *= vLight * (1.0 - 0.05 * mod(cell.x + cell.y, 2.0));
  c += uGlow * vec3(0.30, 0.22, 0.08);
  if (cell.x < 1.0 || cell.x > 6.0 || cell.y < 1.0 || cell.y > 6.0) c = mix(c, vec3(0.078, 0.067, 0.059), 0.55);
  gl_FragColor = vec4(c, 1.0);
}"""
    }
}
