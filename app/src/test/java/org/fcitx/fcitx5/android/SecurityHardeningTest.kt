/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.core.CandidateAction
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.FormattedText
import org.fcitx.fcitx5.android.core.KeyState
import org.fcitx.fcitx5.android.core.KeyStates
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.provider.DataProviderSandbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException

class SecurityHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun providerSandboxAllowsValidPathsAndBlocksPathTraversal() {
        val appExternalRoot = tempFolder.newFolder("Android", "data", "org.fcitx.fcitx5.android")
        val baseDir = File(appExternalRoot, "files").apply { mkdirs() }
        val rimeDir = File(baseDir, "data/rime").apply { mkdirs() }
        val schemaFile = File(rimeDir, "rime_ice.schema.yaml").apply { writeText("schema: {}") }
        // Sibling directory with prefix collision ("files_evil" starts with "files")
        val siblingCollisionDir = File(appExternalRoot, "files_evil").apply { mkdirs() }
        File(siblingCollisionDir, "secret.txt").writeText("top-secret")
        // Internal databases directory outside external files
        val internalDbDir = tempFolder.newFolder("internal", "databases")
        File(internalDbDir, "secure_clbdb").writeText("ciphertext")

        val sandbox = DataProviderSandbox(baseDir)
        assertEquals("files", sandbox.rootDocId)

        val resolvedSchema = sandbox.resolveDocId("files/data/rime/rime_ice.schema.yaml")
        assertEquals(schemaFile.canonicalFile, resolvedSchema)
        assertTrue(sandbox.isChildDocument("files", "files/data/rime/rime_ice.schema.yaml"))
        assertTrue(sandbox.isChildDocument("files/data", "files/data/rime/rime_ice.schema.yaml"))

        // Block ../ traversal escaping baseDir
        assertThrows(SecurityException::class.java) {
            sandbox.resolveDocId("files/../../internal/databases/secure_clbdb")
        }
        assertThrows(SecurityException::class.java) {
            sandbox.resolveDocId("files/../files_evil/secret.txt")
        }
        // Block prefix-collision sibling ("files_evil" starts with "files" as raw string)
        assertThrows(SecurityException::class.java) {
            sandbox.resolveDocId("files_evil/secret.txt")
        }
        assertFalse(sandbox.isChildDocument("files", "files_evil/secret.txt"))
        assertFalse(sandbox.isChildDocument("files", "files/../files_evil/secret.txt"))
    }

    @Test
    fun providerSandboxHidesAndBlocksSecureExportsAndClipboardArtifacts() {
        val appExternalRoot = tempFolder.newFolder("pkg")
        val baseDir = File(appExternalRoot, "files").apply { mkdirs() }

        val exportDir = File(baseDir, "secure-exports").apply { mkdirs() }
        val exportFile = File(exportDir, "secure-clipboard-20261216.fcsc").apply {
            writeText("encrypted-backup")
        }
        val strayBackup = File(baseDir, "manual-backup.FCSC").apply {
            writeText("encrypted-backup-2")
        }
        val strayDb = File(baseDir, "secure_clbdb-wal").apply {
            writeText("wal-bytes")
        }
        val normalThemeDir = File(baseDir, "theme").apply { mkdirs() }
        val normalTheme = File(normalThemeDir, "custom.json").apply { writeText("{}") }

        val sandbox = DataProviderSandbox(baseDir)

        // Normal user files remain visible and accessible
        assertTrue(sandbox.isVisibleEntry(normalThemeDir))
        assertTrue(sandbox.isVisibleEntry(normalTheme))
        assertEquals(normalTheme.canonicalFile, sandbox.resolveDocId("files/theme/custom.json"))

        // Secure export folder, .fcsc backups, and clipboard DB files are invisible and inaccessible
        assertFalse(sandbox.isVisibleEntry(exportDir))
        assertFalse(sandbox.isVisibleEntry(exportFile))
        assertFalse(sandbox.isVisibleEntry(strayBackup))
        assertFalse(sandbox.isVisibleEntry(strayDb))

        assertThrows(FileNotFoundException::class.java) {
            sandbox.resolveDocId("files/secure-exports")
        }
        assertThrows(FileNotFoundException::class.java) {
            sandbox.resolveDocId("files/secure-exports/secure-clipboard-20261216.fcsc")
        }
        assertThrows(FileNotFoundException::class.java) {
            sandbox.resolveDocId("files/manual-backup.FCSC")
        }
        assertThrows(FileNotFoundException::class.java) {
            sandbox.resolveDocId("files/secure_clbdb-wal")
        }
        assertFalse(
            sandbox.isChildDocument(
                "files",
                "files/secure-exports/secure-clipboard-20261216.fcsc"
            )
        )
    }

    @Test
    fun providerSandboxRejectsMaliciousDisplayNamesOnCreateAndRename() {
        val appExternalRoot = tempFolder.newFolder("pkg2")
        val baseDir = File(appExternalRoot, "files").apply { mkdirs() }
        val existing = File(baseDir, "note.yaml").apply { writeText("a: 1") }

        val sandbox = DataProviderSandbox(baseDir)

        val invalidNames = listOf(
            "",
            "   ",
            ".",
            "..",
            "../escape.txt",
            "sub/escape.txt",
            "sub\\escape.txt",
            "bad\u0000name.txt",
            "secure-exports",
            "SECURE-EXPORTS",
            "dump.fcsc",
            "clbdb",
            "clbdb-journal",
            "secure_clbdb",
            "secure_clbdb-shm"
        )
        for (badName in invalidNames) {
            assertThrows("Expected SecurityException for '$badName'", SecurityException::class.java) {
                sandbox.createTargetFile("files", badName)
            }
            assertThrows("Expected SecurityException on rename to '$badName'", SecurityException::class.java) {
                sandbox.resolveRenameTarget(existing.canonicalFile, badName)
            }
        }

        // Valid create & conflict numbering still works cleanly
        val created1 = sandbox.createTargetFile("files", "note.yaml")
        assertEquals("note.yaml (2)", created1.name)
    }

    @Test
    fun fcitxEventsNeverLeakPlaintextOrKeystrokesInToString() {
        val secretCommit = "MySuperSecretBankPassword#9527"
        val secretPreedit = "wodemima9527"
        val secretAux = "私密辅助码"
        val secretCand1 = "机密候选词Alpha"
        val secretCand2 = "私密地址Beta"
        val secretActionText = "置顶私密词条"
        val secretChar = 'Z' // 0x005a, decimal 90

        val commitEvent = FcitxEvent.CommitStringEvent(
            FcitxEvent.CommitStringEvent.Data(text = secretCommit, cursor = secretCommit.length)
        )
        val clientPreeditEvent = FcitxEvent.ClientPreeditEvent(
            FormattedText(arrayOf(secretPreedit), intArrayOf(0), secretPreedit.length)
        )
        val candidateListEvent = FcitxEvent.CandidateListEvent(
            FcitxEvent.CandidateListEvent.Data(
                total = 2,
                candidates = arrayOf(
                    CandidateWord("1", secretCand1, "comment_secret"),
                    CandidateWord("2", secretCand2, "")
                )
            )
        )
        val pagedCandidateEvent = FcitxEvent.PagedCandidateEvent(
            FcitxEvent.PagedCandidateEvent.Data(
                candidates = arrayOf(CandidateWord("1", secretCand1, "comment_secret")),
                cursorIndex = 0,
                layoutHint = FcitxEvent.PagedCandidateEvent.LayoutHint.Horizontal,
                hasPrev = false,
                hasNext = true
            )
        )
        val inputPanelEvent = FcitxEvent.InputPanelEvent(
            FcitxEvent.InputPanelEvent.Data(
                preedit = FormattedText(arrayOf(secretPreedit), intArrayOf(0), 4),
                auxUp = FormattedText(arrayOf(secretAux), intArrayOf(0), -1),
                auxDown = FormattedText(arrayOf(secretAux), intArrayOf(0), -1),
                tabs = arrayOf(CandidateAction(1, secretActionText, false, "", false, false))
            )
        )
        val keyEvent = FcitxEvent.KeyEvent(
            FcitxEvent.KeyEvent.Data(
                sym = KeySym(secretChar.code),
                states = KeyStates(KeyState.Virtual),
                unicode = secretChar.code,
                up = false,
                timestamp = 42
            )
        )
        val unknownEvent = FcitxEvent.UnknownEvent(arrayOf(secretCommit, secretPreedit))

        val renderedLogs = listOf(
            "Handling $commitEvent",
            "Handling $clientPreeditEvent",
            "Handling $candidateListEvent",
            "Handling $pagedCandidateEvent",
            "Handling $inputPanelEvent",
            "Handling $keyEvent",
            "Handling $unknownEvent"
        ).joinToString("\n")

        val forbiddenSubstrings = listOf(
            secretCommit,
            secretPreedit,
            secretAux,
            secretCand1,
            secretCand2,
            "comment_secret",
            secretActionText,
            "0x005a",
            "unicode=${secretChar.code}",
            "=${secretChar.code},"
        )
        for (forbidden in forbiddenSubstrings) {
            assertFalse(
                "Event log leaked sensitive substring '$forbidden' in:\n$renderedLogs",
                renderedLogs.contains(forbidden)
            )
        }
    }
}
