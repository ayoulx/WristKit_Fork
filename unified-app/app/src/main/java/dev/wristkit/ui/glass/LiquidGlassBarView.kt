package dev.wristkit.ui.glass

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RecordingCanvas
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.util.AttributeSet
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.RequiresApi
import java.lang.ref.WeakReference
import java.util.ArrayList

class LiquidGlassBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : FrameLayout(context, attrs, defStyle) {

    private var mBackdrop: WeakReference<View>? = null
    private var mBackdropRenderer: ((Canvas) -> Unit)? = null
    private val mItems: MutableList<View> = ArrayList(4)
    private var mItemCount = 3
    private var mAccent = 0
    private var mNight = false
    private var mNightOverride: Boolean? = null

    private val mDensity: Float
    private val mGlassPad: Int
    private val mDropPad: Int
    private val mDragThresholdPx: Float
    private val mInsetX: Int
    private val mInsetY: Int

    private var mGlassNode: RenderNode? = null
    private var mDropPageNode: RenderNode? = null
    private var mDropNode: RenderNode? = null
    private var mGlassLens: RuntimeShader? = null
    private var mDropLens: RuntimeShader? = null
    private var mInnerShader: RuntimeShader? = null
    private var mRimShader: RuntimeShader? = null
    private var mBloomShader: RuntimeShader? = null
    private var mSaturate: RenderEffect? = null
    private var mBlurEffect: RenderEffect? = null
    private var mChain: RenderEffect? = null
    private var mChainW = 0
    private var mChainH = 0
    private var mGlassOn = true

    private val mSurfacePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mDropWashPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mPressTintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mTintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mInnerShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mRimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mWashPlusPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mBarClip = Path()
    private val mDropClip = Path()
    private val mSelf = IntArray(2)
    private val mSrc = IntArray(2)

    private var mBaseColor = 0

    private val mValue = Spring(1.0f, 1800f, 0.001f, 0f)
    private val mVelocity = Spring(0.5f, 300f, 0.01f, 0f)
    private val mPress = Spring(1.0f, 1600f, 0.001f, 0f)
    private val mScaleX = Spring(0.6f, 420f, 0.001f, 1f)
    private val mScaleY = Spring(0.7f, 420f, 0.001f, 1f)
    private var mFramesRunning = false
    private var mLastNs = 0L
    private var mReleasePending = false

    private var mSelectedIndex = 0
    private var mGestureActive = false
    private var mIsDragging = false
    private var mTouchStartX = 0f
    private var mTouchStartY = 0f
    private var mItemListener: OnItemSelectedListener? = null

    private var mSensorManager: SensorManager? = null
    private var mGravitySensor: Sensor? = null
    private var mLightX = 0f
    private var mLightY = -1f

    private val mScrollListener = ViewTreeObserver.OnScrollChangedListener { invalidateBackdrop() }
    private val mLayoutListener = ViewTreeObserver.OnGlobalLayoutListener { invalidateBackdrop() }
    private var mBgListenersAttached = false

    private var mBackdropDirty = true

    private fun invalidateBackdrop() {
        mBackdropDirty = true
        invalidate()
    }

    init {
        mDensity = resources.displayMetrics.density
        mGlassPad = Math.round(GLASS_REFRACTION_DP * mDensity)
        mDropPad = Math.round((DROP_AMOUNT_DP + 4f) * mDensity)
        mDragThresholdPx = DRAG_THRESHOLD_DP * mDensity
        mInsetX = Math.round(BAR_INSET_DP * mDensity)
        mInsetY = Math.round(BAR_INSET_DP * mDensity)
        setWillNotDraw(false)
        applyTheme()
        prepareEffects()
    }

    fun setBackdrop(backdrop: View?) {
        if (mBackdrop?.get() === backdrop) return
        detachBackgroundListeners()
        mBackdrop = WeakReference(backdrop)
        attachBackgroundListeners()
        invalidateBackdrop()
    }

    fun setBackdropRenderer(renderer: ((Canvas) -> Unit)?) {
        if (mBackdropRenderer === renderer) return
        mBackdropRenderer = renderer
        invalidateBackdrop()
    }

    private fun attachBackgroundListeners() {
        if (mBgListenersAttached || mBackdrop == null) {
            return
        }
        val observer = viewObserver()
        if (observer != null) {
            observer.addOnScrollChangedListener(mScrollListener)
            observer.addOnGlobalLayoutListener(mLayoutListener)
            mBgListenersAttached = true
        }
    }

    private fun detachBackgroundListeners() {
        if (!mBgListenersAttached) {
            return
        }
        val observer = viewObserver()
        if (observer != null) {
            observer.removeOnScrollChangedListener(mScrollListener)
            observer.removeOnGlobalLayoutListener(mLayoutListener)
        }
        mBgListenersAttached = false
    }

    fun setItems(vararg items: View?) {
        mItems.clear()
        for (v in items) {
            if (v != null) {
                mItems.add(v)
            }
        }
        if (mItems.isNotEmpty()) {
            mItemCount = mItems.size
        }
        invalidate()
    }

    fun setItemCount(count: Int) {
        mItemCount = Math.max(1, count)
    }

    fun setAccentColor(color: Int) {
        val next = color or 0xFF000000.toInt()
        if (mAccent == next) return
        mAccent = next
        invalidate()
    }

    fun setOnItemSelectedListener(listener: OnItemSelectedListener?) {
        mItemListener = listener
    }

    fun setPageSwipeProgress(progress: Float) {
        if (mGestureActive) return
        mValue.snapTo(progress.coerceIn(0f, (mItemCount - 1).toFloat()))
        invalidateBackdrop()
    }

    fun setNightMode(night: Boolean) {
        if (mNightOverride == night) return
        mNightOverride = night
        applyTheme()
        invalidateBackdrop()
    }

    fun setSelectedIndex(index: Int, animate: Boolean) {
        var index = index
        index = Math.max(0, Math.min(mItemCount - 1, index))
        mSelectedIndex = index
        if (mGestureActive) {
            return
        }
        if (!animate) {
            mValue.snapTo(index.toFloat())
            mVelocity.snapTo(0f)
            mPress.snapTo(0f)
            mScaleX.snapTo(1f)
            mScaleY.snapTo(1f)
            applyBarScale()
            invalidateBackdrop()
            return
        }
        mValue.animateTo(index.toFloat())
        mVelocity.animateTo(0f)
        releaseDroplet()
        mBackdropDirty = true
        startFrames()
    }

    fun attachPress(item: View, index: Int) {
        item.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> pressDroplet()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> releaseDroplet()
                else -> {}
            }
            false
        }
    }

    fun setPressedState(pressed: Boolean) {
        if (pressed) {
            pressDroplet()
        } else {
            releaseDroplet()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attachBackgroundListeners()
        invalidateBackdrop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) {
            invalidateBackdrop()
        }
    }

    fun refreshBackdrop() {
        invalidateBackdrop()
    }

    override fun onDetachedFromWindow() {
        unregisterTiltSensor()
        detachBackgroundListeners()
        super.onDetachedFromWindow()
    }

    private fun viewObserver(): ViewTreeObserver? {
        val backdrop = mBackdrop?.get()
        val anchor = backdrop ?: this
        val observer = anchor.viewTreeObserver
        return if (observer != null && observer.isAlive) observer else null
    }

    private fun applyTheme() {
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        mNight = mNightOverride ?: (night == Configuration.UI_MODE_NIGHT_YES)
        mBaseColor = if (mNight) 0xFF111111.toInt() else 0xFFF7F7F7.toInt()
        mSurfacePaint.color = if (mNight) 0x262C2C2E else 0x2EFFFFFF
        mDropWashPaint.color = if (mNight) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        mDropWashPaint.alpha = if (mNight) DROP_WASH_DARK else DROP_WASH_LIGHT
        mPressTintPaint.color = 0xFF000000.toInt()
        mPressTintPaint.alpha = 0
        mInnerShadowPaint.style = Paint.Style.FILL
        mWashPlusPaint.color = 0xFFFFFFFF.toInt()
        mWashPlusPaint.xfermode = PLUS
        mBloomPaint.xfermode = PLUS
        mRimPaint.xfermode = PLUS
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyTheme()
        mAccent = 0
        invalidateBackdrop()
    }

    private fun prepareEffects() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            mGlassOn = false
            return
        }
        try {
            mGlassNode = RenderNode("cfGlassBar")
            mDropPageNode = RenderNode("cfDropPage")
            mDropNode = RenderNode("cfDrop")
        } catch (t: Throwable) {
            mGlassOn = false
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val cm = ColorMatrix()
                cm.setSaturation(GLASS_SATURATION)
                mSaturate = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm))
                val sat = mSaturate
                val blur = GLASS_BLUR_DP * mDensity
                mBlurEffect = if (sat == null)
                    RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)
                else
                    RenderEffect.createBlurEffect(blur, blur, sat, Shader.TileMode.CLAMP)
            } catch (t: Throwable) {
                mSaturate = null
                mBlurEffect = null
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                mGlassLens = RuntimeShader(GlassShaders.LENS)
                mDropLens = RuntimeShader(GlassShaders.LENS_DISPERSION)
                mInnerShader = RuntimeShader(GlassShaders.INNER_SHADOW)
                mRimShader = RuntimeShader(GlassShaders.RIM_HIGHLIGHT)
                mBloomShader = RuntimeShader(GlassShaders.BLOOM)
            } catch (t: Throwable) {
                mGlassLens = null
                mDropLens = null
                mInnerShader = null
                mRimShader = null
                mBloomShader = null
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        mBarClip.reset()
        val pw = w - 2 * mInsetX
        val ph = h - 2 * mInsetY
        val r = ph * 0.5f
        mBarClip.addRoundRect(0f, 0f, pw.toFloat(), ph.toFloat(), r, r, Path.Direction.CW)
        mChain = null
        mBackdropDirty = true
        discoverItems()
    }

    private fun pillWidth(): Int {
        return width - 2 * mInsetX
    }

    private fun pillHeight(): Int {
        return height - 2 * mInsetY
    }

    private fun contentPadLeft(): Int {
        return paddingLeft - mInsetX
    }

    private fun contentPadRight(): Int {
        return paddingRight - mInsetX
    }

    private fun contentPadTop(): Int {
        return paddingTop - mInsetY
    }

    private fun contentPadBottom(): Int {
        return paddingBottom - mInsetY
    }

    private fun discoverItems() {
        if (mItems.isNotEmpty()) {
            return
        }
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is ViewGroup) {
                for (j in 0 until child.childCount) {
                    mItems.add(child.getChildAt(j))
                }
                break
            }
        }
        if (mItems.isNotEmpty()) {
            mItemCount = mItems.size
        }
    }

    override fun onDraw(canvas: Canvas) {
        val pw = pillWidth()
        val ph = pillHeight()
        if (pw <= 0 || ph <= 0) {
            return
        }
        canvas.save()
        canvas.translate(mInsetX.toFloat(), mInsetY.toFloat())
        val r = ph * 0.5f
        if (Build.VERSION.SDK_INT >= 29) drawGlass(canvas, pw, ph)
        canvas.drawRoundRect(0f, 0f, pw.toFloat(), ph.toFloat(), r, r, mSurfacePaint)
        drawInteractiveHighlight(canvas, pw, ph)
        drawRimHighlight(canvas, pw, ph, r, GLASS_RIM_ALPHA)
        canvas.restore()
    }

    @RequiresApi(29)
    private fun drawGlass(canvas: Canvas, w: Int, h: Int) {
        val node = mGlassNode ?: return
        if (!mGlassOn || !canvas.isHardwareAccelerated) {
            return
        }
        val backdrop = mBackdrop?.get() ?: return
        if (backdrop.width <= 0 || backdrop.height <= 0) {
            return
        }
        val nw = w + mGlassPad * 2
        val nh = h + mGlassPad * 2
        try {
            if (mBackdropDirty || !node.hasDisplayList()) {
                node.setPosition(0, 0, nw, nh)
                val rc = node.beginRecording(nw, nh)
                try {
                    rc.drawColor(mBaseColor)
                    getLocationOnScreen(mSelf)
                    backdrop.getLocationOnScreen(mSrc)
                    rc.translate(
                        (mGlassPad - (mSelf[0] - mSrc[0]) - mInsetX).toFloat(),
                        (mGlassPad - (mSelf[1] - mSrc[1]) - mInsetY).toFloat()
                    )
                    val renderer = mBackdropRenderer
                    if (renderer == null) backdrop.draw(rc) else renderer(rc)
                } finally {
                    node.endRecording()
                }
                mBackdropDirty = false
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (mChain == null || mChainW != w || mChainH != h) {
                    val lens = mGlassLens
                    val blurEffect = mBlurEffect
                    if (Build.VERSION.SDK_INT >= 33 && lens != null && blurEffect != null) {
                        val radius = h * 0.5f
                        lens.setFloatUniform("size", w.toFloat(), h.toFloat())
                        lens.setFloatUniform("offset", -mGlassPad.toFloat(), -mGlassPad.toFloat())
                        lens.setFloatUniform("cornerRadii", radius, radius, radius, radius)
                        lens.setFloatUniform("refractionHeight", GLASS_REFRACTION_DP * mDensity)
                        lens.setFloatUniform("refractionAmount", -GLASS_REFRACTION_DP * mDensity)
                        lens.setFloatUniform("depthEffect", 1f)
                        mChain = RenderEffect.createChainEffect(
                            RenderEffect.createRuntimeShaderEffect(lens, "content"),
                            blurEffect
                        )
                    } else {
                        mChain = blurEffect
                    }
                    mChainW = w
                    mChainH = h
                }
                mChain?.let { node.setRenderEffect(it) }
            }

            canvas.save()
            canvas.clipPath(mBarClip)
            canvas.translate(-mGlassPad.toFloat(), -mGlassPad.toFloat())
            canvas.drawRenderNode(node)
            canvas.restore()
        } catch (t: Throwable) {
            mGlassOn = false
            invalidate()
        }
    }

    private fun drawInteractiveHighlight(canvas: Canvas, w: Int, h: Int) {
        if (Build.VERSION.SDK_INT < 33) return
        val bloom = mBloomShader ?: return
        val p = mPress.value()
        if (p <= 0.01f) {
            return
        }
        val save = canvas.save()
        canvas.clipPath(mBarClip)
        mWashPlusPaint.alpha = Math.round(0x06 * p)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), mWashPlusPaint)
        bloom.setFloatUniform("size", w.toFloat(), h.toFloat())
        bloom.setFloatUniform("alpha", 0.06f * p)
        bloom.setFloatUniform("radius", Math.min(w.toFloat(), h.toFloat()) * 1.2f)
        val cx = dropletCentreX()
        bloom.setFloatUniform("position", Math.max(0f, Math.min(cx, w.toFloat())), h * 0.5f)
        mBloomPaint.shader = bloom
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), mBloomPaint)
        canvas.restoreToCount(save)
    }

    private fun drawRimHighlight(canvas: Canvas, w: Int, h: Int, radius: Float, alpha: Float) {
        paintRim(canvas, w.toFloat(), h.toFloat(), radius, alpha)
    }

    private fun drawDropRim(canvas: Canvas, left: Float, top: Float,
                            w: Float, h: Float, radius: Float, alpha: Float) {
        val save = canvas.save()
        canvas.translate(left, top)
        paintRim(canvas, w, h, radius, alpha)
        canvas.restoreToCount(save)
    }

    private fun paintRim(canvas: Canvas, w: Float, h: Float, radius: Float, alpha: Float) {
        if (Build.VERSION.SDK_INT < 33) return
        val rim = mRimShader ?: return
        if (alpha <= 0.01f) {
            return
        }
        rim.setFloatUniform("size", w, h)
        rim.setFloatUniform("cornerRadii", radius, radius, radius, radius)
        rim.setFloatUniform("light1", mLightX, mLightY)
        rim.setFloatUniform("light2", -mLightX, -mLightY)
        rim.setFloatUniform("blur", 3f * mDensity)
        rim.setFloatUniform("alpha", alpha)
        mRimPaint.shader = rim
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, mRimPaint)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        canvas.save()
        canvas.translate(mInsetX.toFloat(), mInsetY.toFloat())
        drawDroplet(canvas, pillWidth(), pillHeight())
        canvas.restore()
    }

    private fun drawDroplet(canvas: Canvas, w: Int, h: Int) {
        val innerW = w - contentPadLeft() - contentPadRight()
        val innerH = h - contentPadTop() - contentPadBottom()
        if (innerW <= 0 || innerH <= 0 || mItemCount <= 0) {
            return
        }
        discoverItems()
        val itemW = innerW / mItemCount.toFloat()
        val v = mVelocity.value() / STRETCH_DIVISOR
        val c1 = clamp(v * STRETCH_X, STRETCH_LIMIT)
        val c2 = clamp(v * STRETCH_Y, STRETCH_LIMIT)
        val scaleX = mScaleX.value() / (1f - c1)
        val scaleY = mScaleY.value() * (1f - c2)
        val halfW = itemW * 0.5f * scaleX
        val halfH = innerH * 0.5f * scaleY
        val cx = contentPadLeft() + (mValue.value() + 0.5f) * itemW
        val cy = contentPadTop() + innerH * 0.5f
        val left = cx - halfW
        val top = cy - halfH
        val right = cx + halfW
        val bottom = cy + halfH
        val radius = Math.min(halfW, halfH)
        val p = mPress.value()

        var drewGlass = false
        if (Build.VERSION.SDK_INT >= 31 && mGlassOn && canvas.isHardwareAccelerated) {
            try {
                drewGlass = drawDropGlass(canvas, left, top, right, bottom, radius, p)
            } catch (t: Throwable) {
                mGlassOn = false
            }
        }
        if (!drewGlass) {
            drawDropFallback(canvas, left, top, right, bottom, radius, p)
        }
        if (p > 0f) {
            drawDropRim(canvas, left, top, right - left, bottom - top, radius, 0.12f * p)
            drawDropInnerShadow(canvas, left, top, right - left, bottom - top, radius, p)
        }
    }

    @RequiresApi(31)
    private fun drawDropGlass(canvas: Canvas, left: Float, top: Float,
                              right: Float, bottom: Float, radius: Float, p: Float): Boolean {
        val pageNode = mDropPageNode ?: return false
        val node = mDropNode ?: return false
        val dropLens = mDropLens
        val pw = Math.round(right - left)
        val ph = Math.round(bottom - top)
        if (pw <= 0 || ph <= 0) {
            return false
        }
        val nw = pw + mDropPad * 2
        val nh = ph + mDropPad * 2
        val dx0 = left - mDropPad
        val dy0 = top - mDropPad
        val zoom = 1f + tabZoomBase() * p

        pageNode.setPosition(0, 0, nw, nh)
        val pc = pageNode.beginRecording(nw, nh)
        try {
            pc.drawColor(mBaseColor)
            val backdrop = mBackdrop?.get()
            if (backdrop != null && backdrop.width > 0) {
                getLocationOnScreen(mSelf)
                backdrop.getLocationOnScreen(mSrc)
                pc.translate(
                    (mSrc[0] - mSelf[0] - dx0 - mInsetX),
                    (mSrc[1] - mSelf[1] - dy0 - mInsetY)
                )
                val renderer = mBackdropRenderer
                if (renderer == null) backdrop.draw(pc) else renderer(pc)
            }
        } finally {
            pageNode.endRecording()
        }
        if (mBlurEffect != null) {
            pageNode.setRenderEffect(mBlurEffect)
        }

        node.setPosition(0, 0, nw, nh)
        val rc = node.beginRecording(nw, nh)
        try {
            rc.drawColor(mBaseColor)
            rc.drawRenderNode(pageNode)
            rc.drawRoundRect(
                mDropPad.toFloat(), mDropPad.toFloat(), (mDropPad + pw).toFloat(),
                (mDropPad + ph).toFloat(), radius, radius, mSurfacePaint
            )
            drawDropSurfaceTints(rc, mDropPad.toFloat(), mDropPad.toFloat(),
                (mDropPad + pw).toFloat(), (mDropPad + ph).toFloat(), radius, p)
            drawItemCopies(rc, dx0, dy0, zoom)
        } finally {
            node.endRecording()
        }

        if (Build.VERSION.SDK_INT >= 33 && p > 0.01f && dropLens != null) {
            val band = Math.min(
                DROP_REFRACTION_DP * mDensity,
                Math.min(pw.toFloat(), ph.toFloat()) * 0.5f * 0.45f
            )
            dropLens.setFloatUniform("size", pw.toFloat(), ph.toFloat())
            dropLens.setFloatUniform("offset", -mDropPad.toFloat(), -mDropPad.toFloat())
            dropLens.setFloatUniform("cornerRadii", radius, radius, radius, radius)
            dropLens.setFloatUniform("refractionHeight", band * p)
            dropLens.setFloatUniform(
                "refractionAmount",
                -band * (DROP_AMOUNT_DP / DROP_REFRACTION_DP) * p
            )
            dropLens.setFloatUniform("depthEffect", 1f)
            dropLens.setFloatUniform("chromaticAberration", DROP_ABERRATION)
            node.setRenderEffect(
                RenderEffect.createRuntimeShaderEffect(dropLens, "content")
            )
        } else {
            node.setRenderEffect(null)
        }

        canvas.save()
        mDropClip.reset()
        mDropClip.addRoundRect(left, top, right, bottom, radius, radius, Path.Direction.CW)
        canvas.clipPath(mDropClip)
        canvas.translate(dx0, dy0)
        canvas.drawRenderNode(node)
        canvas.restore()
        return true
    }

    private fun drawDropSurfaceTints(c: Canvas, l: Float, t: Float, r: Float, b: Float,
                                     radius: Float, p: Float) {
        val resting = if (mNight) DROP_WASH_DARK else DROP_WASH_LIGHT
        val washAlpha = Math.round(resting * (1f - p))
        if (washAlpha > 0) {
            mDropWashPaint.alpha = washAlpha
            c.drawRoundRect(l, t, r, b, radius, radius, mDropWashPaint)
        }
        val pressAlpha = Math.round(DROP_PRESS_TINT * p)
        if (pressAlpha > 0) {
            mPressTintPaint.alpha = pressAlpha
            c.drawRoundRect(l, t, r, b, radius, radius, mPressTintPaint)
        }
    }

    private fun drawItemCopies(c: Canvas, dx0: Float, dy0: Float, zoom: Float) {
        if (mItems.isEmpty()) {
            return
        }
        val accent = accentColor()
        getLocationOnScreen(mSelf)
        for (i in mItems.indices) {
            val item = mItems[i]
            if (item.visibility != View.VISIBLE
                || item.width <= 0 || item.height <= 0
            ) {
                continue
            }
            item.getLocationOnScreen(mSrc)
            val save = c.save()
            c.translate(
                mSrc[0] - mSelf[0] - dx0 - mInsetX,
                mSrc[1] - mSelf[1] - dy0 - mInsetY
            )
            c.scale(zoom, zoom, item.width * 0.5f, item.height * 0.5f)
            val iw = item.width.toFloat()
            val ih = item.height.toFloat()
            val layer = c.saveLayer(-iw, -ih, iw * 2f, ih * 2f, null)
            item.draw(c)
            mTintPaint.color = accent
            mTintPaint.xfermode = SRC_ATOP
            c.drawRect(-iw, -ih, iw * 2f, ih * 2f, mTintPaint)
            mTintPaint.xfermode = null
            c.restoreToCount(layer)
            c.restoreToCount(save)
        }
    }

    private fun drawDropFallback(canvas: Canvas, left: Float, top: Float,
                                 right: Float, bottom: Float, radius: Float, p: Float) {
        val save = canvas.save()
        mDropClip.reset()
        mDropClip.addRoundRect(left, top, right, bottom, radius, radius, Path.Direction.CW)
        canvas.clipPath(mDropClip)
        drawDropSurfaceTints(canvas, left, top, right, bottom, radius, p)
        drawItemCopies(canvas, 0f, 0f, 1f + tabZoomBase() * p)
        canvas.restoreToCount(save)
    }

    private fun drawDropInnerShadow(canvas: Canvas, left: Float, top: Float,
                                    w: Float, h: Float, radius: Float, p: Float) {
        if (Build.VERSION.SDK_INT < 33) return
        val shader = mInnerShader ?: return
        val alpha = DROP_INNER_SHADOW_ALPHA * p
        if (alpha <= 0.01f || DROP_INNER_SHADOW_DP <= 0f) {
            return
        }
        val blur = DROP_INNER_SHADOW_DP * mDensity * p
        shader.setFloatUniform("size", w, h)
        shader.setFloatUniform("radius", radius)
        shader.setFloatUniform("blur", blur)
        shader.setFloatUniform("alpha", alpha)
        mInnerShadowPaint.shader = shader
        val save = canvas.save()
        canvas.translate(left, top)
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, mInnerShadowPaint)
        canvas.restoreToCount(save)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) {
            return super.onTouchEvent(event)
        }
        val x = event.x
        val y = event.y
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (x < mInsetX || y < mInsetY || x > width - mInsetX || y > height - mInsetY) {
                    return false
                }
                mTouchStartX = x
                mTouchStartY = y
                mIsDragging = false
                mGestureActive = true
                pressDroplet()
                startFrames()
                true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = x - mTouchStartX
                val dy = y - mTouchStartY
                if (!mIsDragging && (Math.abs(dx) > mDragThresholdPx || Math.abs(dy) > mDragThresholdPx)) {
                    if (Math.abs(dx) > Math.abs(dy)) {
                        mIsDragging = true
                        val parent: ViewParent? = parent
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                if (mIsDragging) {
                    dragTo(x)
                }
                true
            }

            MotionEvent.ACTION_UP -> {
                var fired = -1
                if (mIsDragging) {
                    var target = Math.round(mValue.target())
                    target = Math.max(0, Math.min(mItemCount - 1, target))
                    if (target != mSelectedIndex) {
                        mSelectedIndex = target
                    }
                    settleTo(target)
                    fired = target
                } else {
                    val clicked = indexFromX(x)
                    if (clicked >= 0 && clicked < mItemCount) {
                        mSelectedIndex = clicked
                        settleTo(clicked)
                        fired = clicked
                    }
                }
                releaseDroplet()
                mIsDragging = false
                mGestureActive = false
                if (fired >= 0) {
                    mItemListener?.onItemSelected(fired)
                }
                true
            }

            MotionEvent.ACTION_CANCEL -> {
                settleTo(mSelectedIndex)
                releaseDroplet()
                mIsDragging = false
                mGestureActive = false
                true
            }

            else -> super.onTouchEvent(event)
        }
    }

    private fun indexFromX(x: Float): Int {
        val innerW = width - paddingLeft - paddingRight
        if (innerW <= 0) {
            return -1
        }
        var idx = ((x - paddingLeft) / (innerW / mItemCount.toFloat())).toInt()
        if (idx < 0) {
            idx = 0
        }
        if (idx >= mItemCount) {
            idx = mItemCount - 1
        }
        return idx
    }

    private fun dragTo(x: Float) {
        val innerW = width - paddingLeft - paddingRight
        if (innerW <= 0) {
            return
        }
        val itemW = innerW / mItemCount.toFloat()
        var pos = (x - paddingLeft) / itemW - 0.5f
        pos = Math.max(0f, Math.min((mItemCount - 1).toFloat(), pos))
        mValue.animateTo(pos)
        startFrames()
    }

    private fun settleTo(target: Int) {
        mValue.animateTo(target.toFloat())
        mVelocity.animateTo(0f)
        startFrames()
    }

    private fun pressDroplet() {
        registerTiltSensor()
        mPress.animateTo(1f)
        mScaleX.animateTo(PRESS_SCALE)
        mScaleY.animateTo(PRESS_SCALE)
        startFrames()
    }

    private fun releaseDroplet() {
        mReleasePending = true
        startFrames()
    }

    private fun dropletCentreX(): Float {
        val innerW = pillWidth() - contentPadLeft() - contentPadRight()
        if (innerW <= 0 || mItemCount <= 0) {
            return pillWidth() * 0.5f
        }
        val itemW = innerW / mItemCount.toFloat()
        return contentPadLeft() + (mValue.value() + 0.5f) * itemW
    }

    private fun tabZoomBase(): Float {
        val innerW = pillWidth() - contentPadLeft() - contentPadRight()
        if (innerW <= 0 || mItemCount <= 0) {
            return TAB_ZOOM
        }
        val itemW = innerW / mItemCount.toFloat()
        return if (itemW > 0f) Math.min(0.35f, 16f * mDensity / itemW) else TAB_ZOOM
    }

    private fun applyBarScale() {
        val p = mPress.value()
        val w = pillWidth().toFloat()
        val base = if (w > 0f) Math.min(0.2f, 16f * mDensity / w) else 0.1f
        val s = 1f + base * p
        if (Math.abs(scaleX - s) > 0.0005f || Math.abs(scaleY - s) > 0.0005f) {
            scaleX = s
            scaleY = s
        }
    }

    private fun startFrames() {
        if (mFramesRunning) {
            return
        }
        mFramesRunning = true
        mLastNs = System.nanoTime()
        Choreographer.getInstance().postFrameCallback(mFrame)
    }

    private val mFrame: Choreographer.FrameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        val dt = Math.max(
            0f,
            Math.min((frameTimeNanos - mLastNs) / 1_000_000_000f, 0.032f)
        )
        mLastNs = frameTimeNanos

        val alive: Boolean
        if (mIsDragging && dt > 0f) {
            val before = mValue.value()
            alive = mValue.update(dt)
            val measured = (mValue.value() - before) / dt / Math.max(1, mItemCount - 1)
            mVelocity.animateTo(measured)
        } else {
            alive = mValue.update(dt)
        }
        var aliveAll = alive
        aliveAll = aliveAll or mVelocity.update(dt)
        aliveAll = aliveAll or mPress.update(dt)
        aliveAll = aliveAll or mScaleX.update(dt)
        aliveAll = aliveAll or mScaleY.update(dt)

        if (mReleasePending && !mValue.isRunning()) {
            mReleasePending = false
            mPress.animateTo(0f)
            mScaleX.animateTo(1f)
            mScaleY.animateTo(1f)
            aliveAll = true
        }

        applyBarScale()
        invalidate()
        if (aliveAll) {
            Choreographer.getInstance().postFrameCallback(mFrame)
        } else {
            mFramesRunning = false
            if (!mGestureActive) unregisterTiltSensor()
        }
    }

    private fun registerTiltSensor() {
        if (mSensorManager != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return
        }
        try {
            mSensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
            val sm = mSensorManager ?: return
            mGravitySensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
            if (mGravitySensor == null) {
                mGravitySensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            }
            val sensor = mGravitySensor
            if (sensor != null) {
                sm.registerListener(mTiltListener, sensor, SensorManager.SENSOR_DELAY_UI)
            }
        } catch (ignored: Throwable) {
            mGravitySensor = null
        }
    }

    private fun unregisterTiltSensor() {
        val sm = mSensorManager
        if (sm != null) {
            try {
                sm.unregisterListener(mTiltListener)
            } catch (ignored: Throwable) {
            }
        }
        mSensorManager = null
        mGravitySensor = null
    }

    private val mTiltListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            val e = event ?: return
            val gx = e.values[0]
            val gy = e.values[1]
            var nx = gx
            var ny = -gy
            val len = Math.sqrt((nx * nx + ny * ny).toDouble()).toFloat()
            if (len > 1f) {
                nx /= len
                ny /= len
            } else {
                nx = 0f
                ny = -1f
            }
            val lx = mLightX + (nx - mLightX) * 0.15f
            val ly = mLightY + (ny - mLightY) * 0.15f
            if (Math.abs(lx - mLightX) > 0.004f || Math.abs(ly - mLightY) > 0.004f) {
                mLightX = lx
                mLightY = ly
                invalidate()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        }
    }

    private fun accentColor(): Int {
        if (mAccent != 0) {
            return mAccent
        }
        if (mSelectedIndex >= 0 && mSelectedIndex < mItems.size) {
            val c = firstLabelColor(mItems[mSelectedIndex], 0)
            if (c != 0 && !isNeutral(c)) {
                mAccent = c or 0xFF000000.toInt()
                return mAccent
            }
        }
        return 0xFF00B0F0.toInt()
    }

    fun interface OnItemSelectedListener {
        fun onItemSelected(index: Int)
    }

    companion object {
        private const val GLASS_REFRACTION_DP = 24f
        private const val GLASS_BLUR_DP = 2.5f
        private const val GLASS_SATURATION = 1.5f
        private const val GLASS_RIM_ALPHA = 0.12f

        private const val DROP_REFRACTION_DP = 10f
        private const val DROP_AMOUNT_DP = 14f
        private const val DROP_ABERRATION = 0.5f
        private const val DROP_INNER_SHADOW_DP = 8f
        private const val DROP_INNER_SHADOW_ALPHA = 0f
        private const val TAB_ZOOM = 0.2f
        private const val PRESS_SCALE = 78f / 56f

        private const val BAR_INSET_DP = 16f

        private const val STRETCH_DIVISOR = 10f
        private const val STRETCH_X = 0.75f
        private const val STRETCH_Y = 0.25f
        private const val STRETCH_LIMIT = 0.2f

        private const val DRAG_THRESHOLD_DP = 12f
        private const val SETTLE_FRACTION = 0.025f

        private const val DROP_WASH_LIGHT = 0x0A
        private const val DROP_WASH_DARK = 0x14
        private const val DROP_PRESS_TINT = 0x05

        private val SRC_ATOP = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        private val PLUS = plusXfermode()

        private fun plusXfermode(): PorterDuffXfermode? {
            return try {
                PorterDuffXfermode(PorterDuff.Mode.ADD)
            } catch (t: Throwable) {
                null
            }
        }

        private fun firstLabelColor(v: View?, depth: Int): Int {
            if (depth > 4 || v == null || v.visibility != View.VISIBLE) {
                return 0
            }
            if (v is TextView) {
                return v.currentTextColor or 0xFF000000.toInt()
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    val c = firstLabelColor(v.getChildAt(i), depth + 1)
                    if (c != 0) {
                        return c
                    }
                }
            }
            return 0
        }

        private fun isNeutral(c: Int): Boolean {
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val max = Math.max(r, Math.max(g, b))
            val min = Math.min(r, Math.min(g, b))
            return max - min < 24
        }

        private fun clamp(v: Float, limit: Float): Float {
            return Math.max(-limit, Math.min(limit, v))
        }
    }
}
