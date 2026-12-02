/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonParser;

public class PrepareHarnessWorktreeToolTest
{
    @Test
    public void requiresOperationBeforeAccessingWorktree()
    {
        var result = JsonParser.parseString(new PrepareHarnessWorktreeTool().execute(
            Map.of("repoId", "repo", "projectName", "Demo", "branch", "refs/heads/main"))).getAsJsonObject();
        assertFalse(result.get("success").getAsBoolean());
        assertTrue(result.get("error").getAsString().contains("operation"));
    }
}
