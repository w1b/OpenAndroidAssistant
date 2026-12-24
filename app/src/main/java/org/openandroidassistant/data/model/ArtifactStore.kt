/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.data.model

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Resolves artifact locations on disk and answers "is it installed?". */
@Singleton
class ArtifactStore @Inject constructor(@ApplicationContext private val context: Context) {

  // Internal storage, not getExternalFilesDir: models are mapped into memory, and external storage
  // goes through FUSE.
  fun artifactDir(artifact: Artifact): File = File(context.filesDir, "artifacts/${artifact.id}")

  /** The path consumers load: the model file itself, or the unzipped directory for zips. */
  fun installedPath(artifact: Artifact): File =
    if (artifact.parts.isNotEmpty() || artifact.archiveType != ArchiveType.NONE) File(artifactDir(artifact), artifact.extractDir)
    else File(artifactDir(artifact), artifact.fileName)

  fun isInstalled(artifact: Artifact): Boolean {
    val path = installedPath(artifact)
    if (artifact.parts.isNotEmpty()) return artifact.parts.all { path.resolve(it.fileName).length() == it.sizeBytes }
    return if (artifact.archiveType != ArchiveType.NONE) {
      path.isDirectory &&
        if (artifact.requiredFiles.isEmpty()) {
          path.listFiles()?.isNotEmpty() ?: false
        } else {
          artifact.requiredFiles.all { path.resolve(it).isFile }
        }
    } else {
      path.isFile && path.length() == artifact.sizeBytes
    }
  }

  fun delete(artifact: Artifact) {
    artifactDir(artifact).deleteRecursively()
  }

  /** Frees the gigabytes held by on-device models the app has replaced. */
  fun deleteRetired() {
    for (id in Artifacts.RETIRED) File(context.filesDir, "artifacts/$id").deleteRecursively()
    File(context.filesDir, "litertlm-cache").deleteRecursively()
  }
}
