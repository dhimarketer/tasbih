package expo.modules.tasbihdetector

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.camera.view.PreviewView
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.views.ExpoView
import expo.modules.tasbihdetector.camera.CameraPreviewRegistry

/**
 * Native front-camera preview view. Used ONLY in the enrollment screen and the
 * optional 5-second alignment check modal — never while counting/driving.
 */
class FramingPreviewView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
  private val previewView = PreviewView(context).apply {
    layoutParams = FrameLayout.LayoutParams(
      FrameLayout.LayoutParams.MATCH_PARENT,
      FrameLayout.LayoutParams.MATCH_PARENT,
    )
    scaleType = PreviewView.ScaleType.FILL_CENTER
    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
  }

  init {
    setBackgroundColor(Color.BLACK)
    addView(previewView)
    clipToOutline = true
    outlineProvider = object : ViewOutlineProvider() {
      override fun getOutline(view: View, outline: Outline) {
        outline.setOval(0, 0, view.width, view.height)
      }
    }
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    CameraPreviewRegistry.attach(previewView)
  }

  override fun onDetachedFromWindow() {
    CameraPreviewRegistry.detach(previewView)
    super.onDetachedFromWindow()
  }
}
