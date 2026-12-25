/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.yap

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.PathParser

/** One flat shape of a prop: filled, or stroked when it has a [width]. */
internal class PropPart(data: String, val color: Color, val width: Float = 0f) {
  val path: Path by lazy(LazyThreadSafetyMode.NONE) { PathParser().parsePathString(data).toPath() }
}

/** Where a prop sits in his hands. Two-handed props go in front of him, below his mouth. */
internal class Hold(val x: Float, val y: Float, val turn: Float = 0f, val size: Float = 1.15f, val hand: FloatArray, val otherHand: FloatArray? = null)

private fun side(y: Float = -44f, turn: Float = 0f, size: Float = 1.15f, handY: Float = y + 6f) = Hold(86f, y, turn, size, floatArrayOf(86f, handY, 0f))

private fun front(y: Float, size: Float) = Hold(15f, y, 0f, size, floatArrayOf(48f, y - 13f, -18f), floatArrayOf(-18f, y - 13f, 18f))

/** What Yap holds. Drawn around the grip at (0,0), about 45 units tall. */
enum class YapProp(internal val hold: Hold, internal vararg val parts: PropPart) {
  /** Held out to you when it's your turn: tapping him talks. */
  MIC(
    Hold(84f, -34f, 14f, 1.05f, floatArrayOf(84f, -30f, 0f)),
    PropPart("M-6 -24H6L3.5 9H-3.5Z", YapColors.Blue),
    PropPart(circle(0f, -36f, 13.5f), YapColors.BlueLight),
    PropPart("M-8 -44L8 -28M-11 -37L-1 -27M1 -47L11 -37M8 -44L-8 -28M11 -35L1 -25M-1 -47L-11 -37", YapColors.Blue, 2f),
    PropPart("M-8 -23H8", YapColors.Paper, 5f),
  ),
  UMBRELLA(
    Hold(88f, -52f, 0f, 1.2f, floatArrayOf(88f, -48f, 0f)),
    PropPart("M0 -54V8a6 6 0 0 0 12 0", YapColors.Paper, 4.5f),
    PropPart("M-35 -34C-33 -62 33 -62 35 -34Q29 -41 23.3 -34Q17.5 -41 11.7 -34Q5.8 -41 0 -34Q-5.8 -41 -11.7 -34Q-17.5 -41 -23.3 -34Q-29 -41 -35 -34Z", YapColors.Marks),
    PropPart("M-11.7 -34C-11 -48 -5 -55 0 -55C5 -55 11 -48 11.7 -34Q5.8 -41 0 -34Q-5.8 -41 -11.7 -34Z", YapColors.MarksLight),
  ),
  SNOWFLAKE(
    side(-40f, handY = -28f),
    PropPart("M0 -44V-4M-17.3 -34L17.3 -14M17.3 -34L-17.3 -14", YapColors.BluePale, 5.5f),
    PropPart("M-5 -41L0 -36L5 -41M-5 -7L0 -12L5 -7M-17 -27L-10.5 -28.5L-12 -35M17 -21L10.5 -19.5L12 -13M17 -27L10.5 -28.5L12 -35M-17 -21L-10.5 -19.5L-12 -13", YapColors.Paper, 3.6f),
  ),
  CLOUD(
    side(-46f, handY = -34f),
    PropPart("M-15 -8H15a11 11 0 0 0 1 -22a16 16 0 0 0 -30 -3a12.5 12.5 0 0 0 -1 25Z", YapColors.BluePale),
    PropPart("M-14 -19a8 8 0 0 1 6 -7", YapColors.Paper, 3.6f),
  ),
  ENVELOPE(
    front(-6f, 1.15f),
    PropPart(box(-25f, -36f, 50f, 35f, 6f), YapColors.Paper),
    PropPart("M-20 -31L-3 -17.5Q0 -15 3 -17.5L20 -31", YapColors.Blue, 4f),
  ),
  PHONE(
    Hold(84f, -36f, -40f, 1.15f, floatArrayOf(84f, -46f, 0f)),
    PropPart("M-15 -36Q-15 -6 15 -6", YapColors.Mint, 9f),
    PropPart("M-15 -39L-13.5 -31M9 -7.5L17 -6", YapColors.Mint, 15f),
  ),
  CONTACT(
    side(-34f, 6f, handY = -30f),
    PropPart(box(-24f, -40f, 48f, 38f, 7f), YapColors.Paper),
    PropPart(circle(-9f, -26f, 5.5f), YapColors.Body),
    PropPart("M-18 -10C-18 -20 0 -20 0 -10Z", YapColors.Body),
    PropPart("M7 -28H17M7 -20H17M7 -12H13", YapColors.Blue, 4f),
  ),
  CALENDAR(
    side(-36f, 6f, handY = -30f),
    PropPart(box(-23f, -44f, 46f, 44f, 7f), YapColors.Paper),
    PropPart("M-16 -44H16a7 7 0 0 1 7 7V-31H-23V-37a7 7 0 0 1 7 -7Z", YapColors.Blue),
    PropPart("M-11 -48V-41M11 -48V-41", YapColors.Marks, 5f),
    PropPart(circle(-11f, -21f, 3f) + circle(0f, -21f, 3f) + circle(-11f, -10f, 3f) + circle(0f, -10f, 3f), YapColors.Ink),
    PropPart(circle(11.5f, -15.5f, 6f), YapColors.Body),
  ),
  STOPWATCH(
    side(handY = -36f),
    PropPart(box(-5f, -51f, 10f, 10f, 3f), YapColors.Marks),
    PropPart("M17 -39L21 -43", YapColors.Marks, 6f),
    PropPart(circle(0f, -20f, 23f), YapColors.Marks),
    PropPart(circle(0f, -20f, 16.5f), YapColors.Paper),
    PropPart("M0 -20V-30M0 -20L6 -16", YapColors.Ink, 4f),
  ),
  ALARM(
    side(handY = -38f),
    PropPart("M-20 -39L-12 -45M20 -39L12 -45", YapColors.Marks, 8f),
    PropPart("M-13 -3L-17 3M13 -3L17 3", YapColors.Marks, 6f),
    PropPart(circle(0f, -21f, 22f), YapColors.Blue),
    PropPart(circle(0f, -21f, 15.5f), YapColors.Paper),
    PropPart("M0 -21V-30M0 -21H7", YapColors.Ink, 4f),
  ),
  BELL(
    side(-40f, 8f, handY = -46f),
    PropPart("M-6 -4a6 6 0 0 0 12 0Z", YapColors.MarksDark),
    PropPart("M-22 -7C-14 -14 -18 -40 0 -42C18 -40 14 -14 22 -7Z", YapColors.Marks),
    PropPart("M0 -42V-46", YapColors.Marks, 6f),
  ),
  NOTE(
    side(-32f, 6f, 1.1f, handY = -28f),
    PropPart("M-17 -44H17a5 5 0 0 1 5 5V-12L10 0H-17a5 5 0 0 1 -5 -5V-39a5 5 0 0 1 5 -5Z", YapColors.Marks),
    PropPart("M22 -12H14a4 4 0 0 0 -4 4V0Z", YapColors.MarksDark),
    PropPart("M-13 -33H13M-13 -22H13M-13 -11H0", YapColors.Ink, 4f),
  ),
  MAP(
    front(-4f, 1.3f),
    PropPart("M-26 -33L-9 -38L9 -33L26 -38V-5L9 0L-9 -5L-26 0Z", YapColors.Paper),
    PropPart("M-9 -38L9 -33V0L-9 -5Z", YapColors.BluePale),
    PropPart("M-20 -9Q-14 -22 -3 -15T12 -21", YapColors.Blue, 3.5f),
    PropPart("M14 -20C5 -31 5 -44 14 -44S23 -31 14 -20Z", YapColors.Tongue),
    PropPart(circle(14f, -35f, 3.4f), YapColors.Paper),
  ),
  LENS(
    Hold(60f, -21f, -28f, 1.55f, floatArrayOf(62f, -18f, -20f)),
    PropPart("M0 4L0 -14", YapColors.Marks, 9f),
    PropPart(circle(0f, -34f, 17f), Color(0xFFFFB184)),
    PropPart("M1 -28V-39", YapColors.Ink, 12f),
    PropPart(circle(0f, -34f, 17.5f), YapColors.Blue, 6.5f),
  ),
  MUSIC(
    side(-44f, 8f, handY = -38f),
    PropPart("M-9 -8V-42L14 -47V-13", YapColors.Marks, 6f),
    PropPart("M-8 -39L13 -43.5", YapColors.Marks, 9f),
    PropPart("M-6 -7A9 7 -18 1 1 -23 -3A9 7 -18 1 1 -6 -7Z", YapColors.Marks),
    PropPart("M17 -12A9 7 -18 1 1 0 -8A9 7 -18 1 1 17 -12Z", YapColors.Marks),
  ),
  APPS(
    side(-34f, 6f, handY = -28f),
    PropPart(box(-22f, -44f, 44f, 44f, 10f), YapColors.Paper),
    PropPart(box(-15f, -37f, 13f, 13f, 4f), YapColors.Body),
    PropPart(box(2f, -37f, 13f, 13f, 4f), YapColors.Marks),
    PropPart(box(-15f, -20f, 13f, 13f, 4f), YapColors.Mint),
    PropPart(box(2f, -20f, 13f, 13f, 4f), YapColors.Blue),
  ),
  SWITCH(
    Hold(90f, -34f, 0f, 1.05f, floatArrayOf(86f, -26f, 0f, 1f)),
    PropPart(box(-28f, -32f, 56f, 30f, 15f), YapColors.Mint),
    PropPart(circle(13f, -17f, 11f), YapColors.Paper),
  ),
  TORCH(
    Hold(84f, -40f, 12f, 1.1f, floatArrayOf(84f, -34f, 0f)),
    PropPart("M-11 -26L-24 -62H24L11 -26Z", YapColors.MarksLight.copy(alpha = 0.55f)),
    PropPart("M0 8V-10", YapColors.Blue, 13f),
    PropPart("M-12 -26H12L7 -14H-7Z", YapColors.BlueLight),
    PropPart("M-12 -26H12", YapColors.Paper, 4f),
  ),
  MOON(
    side(-44f, handY = -34f),
    PropPart("M8 -44A20 20 0 1 0 18 -14A17 17 0 0 1 8 -44Z", YapColors.Marks),
    PropPart("M18 -40V-32M14 -36H22", YapColors.Paper, 3f),
  ),
  KEY(
    side(-44f, 14f, handY = -40f),
    PropPart("M0 -20V6M0 -4H9M0 6H7", YapColors.Marks, 7f),
    PropPart(circle(0f, -31f, 10f), YapColors.Marks, 8f),
  ),
  PLUG(
    Hold(88f, -34f, 0f, 1.1f, floatArrayOf(88f, -30f, 0f)),
    PropPart("M0 0Q2 14 -8 20T-10 40", YapColors.BlueLight, 5f),
    PropPart(box(-11f, -22f, 22f, 23f, 6f), YapColors.Paper),
    PropPart("M-5 -24V-32M5 -24V-32", YapColors.Marks, 4.5f),
  );

  /** Off to one side, so it doesn't cover his mouth while he talks. */
  internal val aside: Hold = if (hold.otherHand == null) hold else side(-30f, 6f, 1.05f, handY = -26f)
}

private fun circle(x: Float, y: Float, r: Float) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0Z"

private fun box(x: Float, y: Float, w: Float, h: Float, r: Float) =
  "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}h${-(w - 2 * r)}a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}Z"
