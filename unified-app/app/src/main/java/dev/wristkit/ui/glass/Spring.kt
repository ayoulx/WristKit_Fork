package dev.wristkit.ui.glass

import kotlin.math.abs
import kotlin.math.sqrt

class Spring(
    private val mDampingRatio: Float,
    private val mStiffness: Float,
    private val mThreshold: Float,
    initial: Float
) {
    private var mValue: Float = initial
    private var mVelocity: Float = 0f
    private var mTarget: Float = initial
    private var mRunning: Boolean = false

    constructor(dampingRatio: Float, stiffness: Float) : this(dampingRatio, stiffness, 0.001f, 0f)

    fun value(): Float = mValue
    fun target(): Float = mTarget
    fun velocity(): Float = mVelocity
    fun isRunning(): Boolean = mRunning

    fun animateTo(target: Float) {
        if (mTarget != target) {
            mTarget = target
            mRunning = true
        }
    }

    fun snapTo(value: Float) {
        mValue = value
        mTarget = value
        mVelocity = 0f
        mRunning = false
    }

    fun update(dt: Float): Boolean {
        if (!mRunning) return false
        var remaining = Math.min(dt, 0.064f)
        val damping = 2f * mDampingRatio * sqrt(mStiffness.toDouble()).toFloat()
        while (remaining > 0f) {
            val step = Math.min(remaining, 1f / 240f)
            remaining -= step
            val accel = -mStiffness * (mValue - mTarget) - damping * mVelocity
            mVelocity += accel * step
            mValue += mVelocity * step
        }
        if (abs(mValue - mTarget) < mThreshold && abs(mVelocity) < mThreshold * 10f) {
            mValue = mTarget
            mVelocity = 0f
            mRunning = false
        }
        return mRunning
    }
}
