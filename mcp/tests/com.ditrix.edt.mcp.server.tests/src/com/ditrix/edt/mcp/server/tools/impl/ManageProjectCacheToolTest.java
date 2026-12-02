package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertTrue;

import java.util.Map;
import org.junit.Test;

public class ManageProjectCacheToolTest
{
    @Test public void requiresTheCacheKey()
    {
        String result = new ManageProjectCacheTool().execute(Map.of("repoId", "app", "projectName", "Base",
            "branch", "refs/heads/main", "operation", "read"));
        assertTrue(result.contains("projectKey"));
    }
}
