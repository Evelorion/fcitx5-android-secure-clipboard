/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.core.data.DataDescriptor
import org.fcitx.fcitx5.android.core.data.DataHierarchy
import org.fcitx.fcitx5.android.core.data.FileSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataHierarchyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun findMissingEntriesDetectsMissingAndTruncatedFiles() {
        val baseDir = tempFolder.newFolder("data")
        val emptySha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        val nonEmptySha = "ef87504f3f3b72e5a51d6267e10d9abba229678b1f24339d198161df00000000"

        val descriptor = DataDescriptor(
            sha256 = "desc-hash",
            files = mapOf(
                "usr/share/fcitx5/addon" to "",
                "usr/share/fcitx5/addon/androidfrontend.conf" to nonEmptySha,
                "usr/share/fcitx5/addon/clipboard.conf" to nonEmptySha,
                "usr/share/fcitx5/addon/empty.conf" to emptySha
            ),
            symlinks = mapOf(
                "usr/share/fcitx5/addon/link.conf" to "usr/share/fcitx5/addon/androidfrontend.conf"
            )
        )
        val hierarchy = DataHierarchy().apply {
            install(descriptor, FileSource.Main)
        }

        // Only androidfrontend.conf (non-empty) and empty.conf (legitimately 0 bytes) exist
        val frontend = baseDir.resolve("usr/share/fcitx5/addon/androidfrontend.conf").apply {
            parentFile?.mkdirs()
            writeText("[Addon]\nName=Android Frontend\n")
        }
        assertTrue(frontend.length() > 0)
        baseDir.resolve("usr/share/fcitx5/addon/empty.conf").writeText("")
        // clipboard.conf exists but is truncated to 0 bytes
        baseDir.resolve("usr/share/fcitx5/addon/clipboard.conf").writeText("")

        val (missingFiles, missingSymlinks) = hierarchy.findMissingEntries(baseDir) { false }

        assertEquals(
            setOf(
                "usr/share/fcitx5/addon/clipboard.conf"
            ),
            missingFiles
        )
        assertEquals(setOf("usr/share/fcitx5/addon/link.conf"), missingSymlinks)

        // Delete androidfrontend.conf and verify it is also detected
        assertTrue(frontend.delete())
        val (missingAfterDelete, _) = hierarchy.findMissingEntries(baseDir) { false }
        assertEquals(
            setOf(
                "usr/share/fcitx5/addon/androidfrontend.conf",
                "usr/share/fcitx5/addon/clipboard.conf"
            ),
            missingAfterDelete
        )
    }
}
