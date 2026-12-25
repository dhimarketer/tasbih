package expo.modules.tasbihdetector

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import androidx.camera.view.PreviewView
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.views.ExpoView
import expo.modules.tasbihdetector.camera.CameraPreviewRegistry

/**
 * Native front-camera preview view. Used ONLY in the enrollment screen and the
 * optional 5-second alignment check modal — never while counting/driving.
 *
 * Sets [shouldUseAndroidLayout] = true and explicitly measures/lays out the
 * inner CameraX [PreviewView] in [onLayout] because React Native / Fabric lays
 * out host views directly via Yoga without running Android's measure pass on
 * natively-added children (which otherwise leaves PreviewView at 0x0 / black).
 */
class FramingPreviewView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
  override val shouldUseAndroidLayout: Boolean = true

  private val previewView = PreviewView(context).apply {
    layoutParams = LayoutParams(
      LayoutParams.MATCH_PARENT,
      LayoutParams.MATCH_PARENT,
    )
    scaleType = PreviewView.ScaleType.FILL_CENTER
    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
  }

  private var ovalClip = true

  init {
    setBackgroundColor(Color.BLACK)
    addView(previewView)
    clipToOutline = true
    outlineProvider = object : ViewOutlineProvider() {
      override fun getOutline(view: View, outline: Outline) {
        if (view.width <= 0 || view.height <= 0) return
        if (ovalClip) {
          outline.setOval(0, 0, view.width, view.height)
        } else {
          outline.setRect(0, 0, view.width, view.height)
        }
      }
    }
  }

  fun setOvalClip(oval: Boolean) {
    if (ovalClip != oval) {
      ovalClip = oval
      invalidateOutline()
    }
  }

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    val w = (r - l).coerceAtLeast(0)
    val h = (b - t).coerceAtLeast(0)
    if (w > 0 && h > 0) {
      previewView.measure(
        MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
      )
      previewView.layout(0, 0, w, h)
    }
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    invalidateOutline()
    if (w > 0 && h > 0) {
      post {
        if (width > 0 && height > 0) {
          previewView.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
          )
          previewView.layout(0, 0, width, height)
        }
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
