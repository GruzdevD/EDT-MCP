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
    @Override public String getDescription() { return "Check local harness locks, prepare ignore rules, or compare authorized branch tips."; }
    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object().stringProperty("repoId","Authorized alias.",true).stringProperty("projectName","EDT project.",true)
            .stringProperty("branch","Full checked-out branch.",true)
            .enumProperty("operation","Bootstrap operation.",true,"preflight","ignore","compare")
            .stringProperty("remote","Configured remote alias for compare.")
            .stringProperty("ticket","Optional exact ticket key for the archived change check.")
            .stringProperty("ownerKey","Optional originating runtime key for preflight ownership.").build();
    }
    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Request processed.",true).stringProperty("status","Outcome.")
            .objectProperty("rules","Effective ignore outcomes.").booleanProperty("trackedCache","Cache already indexed.")
            .stringProperty("localSha","Local tip.").stringProperty("remoteSha","Remote tip.")
            .integerProperty("ahead","Commits only on local branch.").integerProperty("behind","Commits only on remote branch.").build();
    }
    @Override public String execute(Map<String,String> params)
    {
        String missing = JsonUtils.requireArguments(params,"repoId","projectName","branch","operation");
        if (missing != null) { return missing; }
        try
        {
            return HarnessBootstrap.run(JsonUtils.extractStringArgument(params, "repoId"),
                JsonUtils.extractStringArgument(params, "projectName"), JsonUtils.extractStringArgument(params, "branch"),
                JsonUtils.extractStringArgument(params, "operation"), JsonUtils.extractStringArgument(params, "remote"),
                JsonUtils.extractStringArgument(params, "ticket"), JsonUtils.extractStringArgument(params, "ownerKey")).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Bootstrap unavailable.").toJson(); }
    }
}
