package dev.screenlens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView

/** Point at a menu, sign or label and press the button. The photo stays in memory and is never saved. */
class CameraActivity : ComponentActivity() {
    private val ui by lazy { Ui(this) }
    private lateinit var camera: LifecycleCameraController
    private lateinit var shutter: Button
    private lateinit var hint: TextView
    private var light = false
    private var near = true
    private var busy = false
    private val card get() = intent.getBooleanExtra("card", false) // for the order card, not to be read

    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) camera.bindToLifecycle(this) else hint.text = "Camera access is off. You can still pick a photo."
    }
    private val pick = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) { wait(true); Lens.grab.execute { val b = Lens.decode(this, uri); runOnUiThread { if (b == null) failed("That picture could not be opened") else open(b, picked = true) } } }
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        camera = LifecycleCameraController(this).apply {
            setEnabledUseCases(CameraController.IMAGE_CAPTURE)
            imageCaptureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY // small print matters more than speed
        }
        val preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; controller = camera; contentDescription = "Camera view. Pinch to zoom, tap to focus." }
        hint = ui.text("Hold steady. Tilt to avoid shine on plastic menus.", 15f).apply { gravity = Gravity.CENTER; setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12)) }
        shutter = ui.button(if (card) "Add to card" else "Translate", Ui.ACCENT) { shoot() }.apply { textSize = 18f }
        lateinit var lamp: Button; lateinit var zoom: Button
        lamp = ui.icon(R.drawable.ic_light, "Light") { light = !light; camera.enableTorch(light); ui.paint(lamp, if (light) Ui.ACCENT else Ui.RAISED) }
        zoom = ui.button("3×") { near = !near; camera.setZoomRatio(if (near) 1f else 3f); zoom.text = if (near) "3×" else "1×" }.apply { contentDescription = "Zoom for wall menus" }
        fun side(b: View) = LinearLayout.LayoutParams(0, ui.dp(56), 1f).also { it.marginStart = ui.dp(4); it.marginEnd = ui.dp(4) }
        val small = LinearLayout(this).apply {
            listOf(lamp, zoom, ui.icon(R.drawable.ic_photos, "Photos") { pick.launch("image/*") }, ui.icon(R.drawable.ic_close, "Close") { finish() }).forEach { addView(it.apply { setPadding(0, 0, 0, 0) }, side(it)) }
        }
        setContentView(ui.column().apply {
            fitsSystemWindows = true; setBackgroundColor(Color.BLACK)
            addView(FrameLayout(context).apply { addView(preview) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(hint)
            addView(small, LinearLayout.LayoutParams(-1, -2).apply { setMargins(ui.dp(12), 0, ui.dp(12), ui.dp(12)) })
            addView(shutter, LinearLayout.LayoutParams(-1, ui.dp(72)).apply { setMargins(ui.dp(16), 0, ui.dp(16), ui.dp(16)) })
        })
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) camera.bindToLifecycle(this)
        else ask.launch(Manifest.permission.CAMERA)
    }

    override fun onStart() { super.onStart(); Front.enter() }
    override fun onStop() { super.onStop(); Front.leave() }

    /** Either volume key works as the shutter, for one hand. */
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP) return super.onKeyDown(code, e)
        if (e.repeatCount == 0) shoot()
        return true
    }

    private fun wait(on: Boolean) { busy = on; shutter.isEnabled = !on; shutter.text = if (on) "One moment…" else if (card) "Add to card" else "Translate" }
    private fun failed(why: String) { wait(false); Toast.makeText(this, why, Toast.LENGTH_LONG).show() }

    private fun shoot() {
        if (busy) return
        wait(true)
        runCatching {
            camera.takePicture(Lens.grab, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(p: ImageProxy) {
                    val b = runCatching { p.use { upright(it.toBitmap(), it.imageInfo.rotationDegrees) } }.getOrNull()
                    runOnUiThread { if (b == null) failed("The photo failed. Try again.") else open(b) }
                }
                override fun onError(e: ImageCaptureException) = runOnUiThread { failed("The photo failed. Try again.") }
            })
        }.onFailure { failed("The camera is not ready yet") }
    }

    private fun upright(b: Bitmap, turn: Int): Bitmap {
        val k = minOf(1f, 2800f / maxOf(b.width, b.height))
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postScale(k, k); postRotate(turn.toFloat()) }, true)
    }

    private fun open(b: Bitmap, picked: Boolean = false) {
        if (isDestroyed) return
        if (card) { Tray.open(this); Tray.add(b); finish(); return }
        Lens.pending = Shot(b, "", emptyList(), photo = true, picked = picked)
        startActivity(Intent(this, LensActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
