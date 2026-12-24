/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.data.model

/**
 * A downloadable artifact: the local model, speech recognition, the optional voice. Artifacts live
 * under internal storage `<filesDir>/artifacts/<id>/`.
 */
enum class ArchiveType {
  NONE,
  ZIP,
  TAR_BZ2,
}

/** One file of a multi-file artifact, downloaded as is into the artifact's [Artifact.extractDir]. */
data class ArtifactPart(val url: String, val fileName: String, val sizeBytes: Long)

data class Artifact(
  /** Stable id; also the artifact's directory name. */
  val id: String,
  val displayName: String,
  val url: String,
  /** Downloaded file name inside the artifact dir (the zip name for zip artifacts). */
  val fileName: String,
  val sizeBytes: Long,
  val archiveType: ArchiveType = ArchiveType.NONE,
  /** For archives: the directory (relative to the artifact dir) the archive extracts to. */
  val extractDir: String = "",
  /** Optional directory inside an archive to extract; other entries are ignored. */
  val archivePrefix: String = "",
  /** Optional lowercase SHA-256 digest for integrity verification after download. */
  val sha256: String = "",
  /** Files that must exist below [extractDir] before an extracted artifact is considered ready. */
  val requiredFiles: List<String> = emptyList(),
  /**
   * Set for artifacts published as separate files: each is downloaded into [extractDir] and
   * nothing is unpacked. [url], [fileName] and [archiveType] are then unused.
   */
  val parts: List<ArtifactPart> = emptyList(),
)

object Artifacts {
  private const val OMNI_FILES =
    "https://huggingface.co/LiquidAI/LFM3-Omni-2B-GGUF/resolve/d508b88f08a5b4286f2d2805a6a8d69a0ff44c72/"

  /** LFM3-Omni 2B by Liquid AI, for llama.cpp: the on-device model. LFM Open License v1.0. */
  val OMNI =
    Artifact(
      id = "lfm3-omni-2b",
      displayName = "LFM3 Omni",
      url = OMNI_FILES + "LFM3-Omni-2B-Q4_0.gguf",
      fileName = "LFM3-Omni-2B-Q4_0.gguf",
      sizeBytes = 1_049_617_920L,
      sha256 = "6d2273a383b92dd7c5db0eb4c8dfeae13e805b485a6621c4b391ae179c2b5f28",
    )

  /** Its audio encoder, for hearing the user directly. */
  val OMNI_EARS =
    Artifact(
      id = "lfm3-omni-2b-ears",
      displayName = "LFM3 Omni hearing",
      url = OMNI_FILES + "mmproj-LFM3-Omni-2B-Q4_0.gguf",
      fileName = "mmproj-LFM3-Omni-2B-Q4_0.gguf",
      sizeBytes = 270_576_544L,
      sha256 = "c7341273f1757b33ccd9e6f8b17007eb81307d26c90d8c36c22efb45fd3d82eb",
    )

  /** Artifact ids of on-device models the app no longer has. */
  val RETIRED = listOf("gemma-4-e2b-it", "gemma-4-e4b-it", "qwen3.5-0.8b", "qwen3.5-2b", "granite-4.2-3b")

  /**
   * Stable, full-precision KittenTTS Nano v0.8 model from sherpa-onnx's official arm64 Android
   * engine package. The APK is a ZIP container and installs dramatically faster on Android than
   * the release catalog's bzip2 archive; only its architecture-independent model assets are kept.
   */
  val KITTEN_TTS_NANO_EN =
    Artifact(
      id = "kitten-tts-nano-en-v0-8-fp32",
      displayName = "KittenTTS Nano English",
      url =
        "https://huggingface.co/csukuangfj2/sherpa-onnx-apk/resolve/main/" +
          "tts-engine-new/1.13.4/" +
          "sherpa-onnx-1.13.4-arm64-v8a-eng-tts-engine-kitten-nano-en-v0_8-fp32.apk",
      fileName = "kitten-nano-en-v0_8-fp32.apk",
      sizeBytes = 82_037_420L,
      archiveType = ArchiveType.ZIP,
      extractDir = "model",
      archivePrefix = "assets/kitten-nano-en-v0_8-fp32/",
      sha256 = "11bf7627512fcd68054698c3448455ef3745533d37941f2fddcbc21a9a6966fe",
      requiredFiles =
        listOf("model.fp32.onnx", "voices.bin", "tokens.txt", "espeak-ng-data/phontab"),
    )

  /**
   * NVIDIA Parakeet TDT 0.6B v3 (int8) for sherpa-onnx: transcripts, voice approval, history.
   * Separate files from the sherpa-onnx author's Hugging Face mirror, pinned to a commit; the same
   * files as the GitHub release's .tar.bz2, which took many minutes to unpack on the phone.
   * CC-BY-4.0.
   */
  val SPEECH = parakeet()

  private fun parakeet(): Artifact {
    val base = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/2bda32ec70b097a55adaa07d9a7173915b43cc78/"
    val parts =
      listOf(
        ArtifactPart(base + "encoder.int8.onnx", "encoder.int8.onnx", 652_184_281L),
        ArtifactPart(base + "decoder.int8.onnx", "decoder.int8.onnx", 11_845_275L),
        ArtifactPart(base + "joiner.int8.onnx", "joiner.int8.onnx", 6_355_277L),
        ArtifactPart(base + "tokens.txt", "tokens.txt", 93_939L),
      )
    return Artifact(
      id = "parakeet-tdt-0.6b-v3-int8",
      displayName = "Speech recognition",
      url = "",
      fileName = "",
      sizeBytes = parts.sumOf { it.sizeBytes },
      extractDir = "model",
      parts = parts,
    )
  }
}
