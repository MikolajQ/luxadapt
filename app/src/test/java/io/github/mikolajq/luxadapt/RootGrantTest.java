/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** The su call, against stand-in su scripts. */
public class RootGrantTest {

    @Rule public final TemporaryFolder tmp = new TemporaryFolder();

    private String su(String body) throws Exception {
        File f = tmp.newFile();
        Files.write(f.toPath(), ("#!/bin/sh\n" + body + "\n").getBytes(StandardCharsets.UTF_8));
        assertTrue(f.setExecutable(true));
        return f.getPath();
    }

    @Test
    public void passesTheScriptAsOneArgument() throws Exception {
        assertEquals("su: exit 0, 2 -c a b && c", RootGrant.exec(su("echo \"$# $1 $2\""), "a b && c", 5000));
    }

    @Test
    public void grantsPermissionsAndBackgroundForTheUser() {
        assertEquals("/system/bin/pm grant --user 10 x.y android.permission.CONFIGURE_DISPLAY_BRIGHTNESS"
                + " && /system/bin/pm grant --user 10 x.y android.permission.BRIGHTNESS_SLIDER_USAGE"
                + " && { /system/bin/dumpsys deviceidle whitelist +x.y"
                + "; /system/bin/cmd appops set --user 10 x.y AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore; }",
                RootGrant.script("x.y", 10));
    }

    @Test
    public void reportsDenial() throws Exception {
        assertEquals("su: exit 13, Permission denied",
                RootGrant.exec(su("echo 'Permission denied' >&2; exit 13"), "x", 5000));
    }

    @Test
    public void missingSuIsNotAnError() {
        assertEquals("su not available", RootGrant.exec(tmp.getRoot() + "/none", "x", 5000));
    }

    @Test
    public void inputIsClosed() throws Exception {
        assertEquals("su: exit 0", RootGrant.exec(su("cat"), "x", 5000));
    }

    @Test(timeout = 5000)
    public void unansweredPromptTimesOut() throws Exception {
        assertEquals("su: no answer", RootGrant.exec(su("exec sleep 30"), "x", 300));
    }
}
