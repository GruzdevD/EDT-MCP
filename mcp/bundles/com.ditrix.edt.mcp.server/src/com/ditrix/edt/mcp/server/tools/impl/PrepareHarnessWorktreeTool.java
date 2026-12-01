package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.HarnessBootstrap;

public final class PrepareHarnessWorktreeTool implements IMcpTool
{
    public static final String NAME = "prepare_harness_worktree";
    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override public String getDescription() { return "Prepare harness ignore rules or compare tips with an authorized remote."; }
    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object().stringProperty("repoId","Authorized alias.",true).stringProperty("projectName","EDT project.",true)
            .stringProperty("branch","Full checked-out branch.",true).enumProperty("operation","Bootstrap operation.",true,"ignore","compare")
            .stringProperty("remote","Configured remote alias for compare.").build();
    }
    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Request processed.",true).stringProperty("status","Outcome.")
            .objectProperty("rules","Effective ignore outcomes.").booleanProperty("trackedCache","Cache already indexed.")
            .stringProperty("localSha","Local tip.").stringProperty("remoteSha","Remote tip.")
            .integerProperty("ahead","Commits only on local branch.").integerProperty("behind","Commits only on remote branch.").build();
    }
    @Override public String execute(Map<String,String> p)
    {
        String missing = JsonUtils.requireArguments(p,"repoId","projectName","branch","operation");
        if (missing != null) { return missing; }
        try
        {
            return HarnessBootstrap.run(arg(p,"repoId"),arg(p,"projectName"),arg(p,"branch"),arg(p,"operation"),arg(p,"remote")).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Bootstrap unavailable.").toJson(); }
    }
    private static String arg(Map<String,String> p,String k) { return JsonUtils.extractStringArgument(p,k); }
}
