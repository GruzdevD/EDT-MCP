package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertTrue;

import java.util.Map;
import org.junit.Test;

public class ManageOpenSpecIntentToolTest
{
    @Test public void requiresTheWorktreeRef()
    {
        String result = new ManageOpenSpecIntentTool().execute(Map.of("repoId", "app", "projectName", "Base",
            "operation", "read"));
        assertTrue(result.contains("branch"));
    }
}
