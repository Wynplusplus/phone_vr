/*
 * NovaVR - Your Smartphone. Your Virtual Workspace.
 * Copyright (C) 2026 NovaVR contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.cardboard

import com.google.cardboard.proto.CardboardDevice

/** Human readable summary of a headset (viewer) profile. */
data class HeadsetInfo(
    val vendor: String,
    val model: String,
    val interLensDistanceMm: Float,
    val screenToLensDistanceMm: Float,
)

/**
 * Helpers for the serialized `cardboard.DeviceParams` protobuf used by the SDK.
 *
 * NovaVR does not scan viewer QR codes (that needs camera + Play Services), so
 * instead it lets the user fine-tune the most important optical parameter,
 * the lens separation, on top of the selected base profile.
 */
object DeviceParams {

    fun describe(params: ByteArray): HeadsetInfo? = runCatching {
        val p = CardboardDevice.DeviceParams.parseFrom(params)
        HeadsetInfo(
            vendor = p.vendor.ifBlank { "Unknown" },
            model = p.model.ifBlank { "Cardboard viewer" },
            interLensDistanceMm = p.interLensDistance * 1000f,
            screenToLensDistanceMm = p.screenToLensDistance * 1000f,
        )
    }.getOrNull()

    /**
     * Starting point for the VR Shinecon. Its maker publishes no lens data, so
     * these are typical figures for its large, adjustable lenses; the fit page
     * tunes them by eye. The edge of the view is where the Fairphone-sized
     * screen ends rather than Cardboard V1's narrow 40 degrees.
     */
    fun shinecon(cardboardV1: ByteArray): ByteArray =
        CardboardDevice.DeviceParams.parseFrom(cardboardV1).toBuilder()
            .setVendor("VR Shinecon")
            .setModel("Adjustable headset")
            .setInterLensDistance(0.062f)
            .setVerticalAlignment(CardboardDevice.DeviceParams.VerticalAlignmentType.CENTER)
            .clearLeftEyeFieldOfViewAngles()
            .addAllLeftEyeFieldOfViewAngles(List(4) { 46f })
            .build().toByteArray()

    /**
     * Adapts [params] to a clamp-style plastic headset: the phone is held
     * centred on the lenses (Cardboard rests it on a tray), and lens distance
     * and distortion strength can be tuned by eye.
     */
    fun forClampHeadset(
        params: ByteArray,
        interLensDistanceMm: Float?,
        screenToLensDistanceMm: Float?,
        distortionScale: Float,
    ): ByteArray = runCatching {
        val base = CardboardDevice.DeviceParams.parseFrom(params)
        val b = base.toBuilder()
            .setVerticalAlignment(CardboardDevice.DeviceParams.VerticalAlignmentType.CENTER)
        if (interLensDistanceMm != null) b.setInterLensDistance(interLensDistanceMm / 1000f)
        if (screenToLensDistanceMm != null) b.setScreenToLensDistance(screenToLensDistanceMm / 1000f)
        b.clearDistortionCoefficients()
        base.distortionCoefficientsList.forEach { b.addDistortionCoefficients(it * distortionScale) }
        b.build().toByteArray()
    }.getOrDefault(params)

    /**
     * Returns [params] with the lens separation replaced. Returns the input
     * unchanged when [interLensDistanceMm] is null or parsing fails.
     */
    fun withInterLensDistance(params: ByteArray, interLensDistanceMm: Float?): ByteArray {
        if (interLensDistanceMm == null) return params
        return runCatching {
            CardboardDevice.DeviceParams.parseFrom(params)
                .toBuilder()
                .setInterLensDistance(interLensDistanceMm / 1000f)
                .build()
                .toByteArray()
        }.getOrDefault(params)
    }
}
