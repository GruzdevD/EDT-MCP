package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.VerifiedPublication;

public final class PublishVerifiedCommitTool implements IMcpTool
{
    public static final String NAME = "publish_verified_commit";
    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override public String getDescription() { return "Publish a confirmed plan SHA to its permitted remote branch."; }
    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object().stringProperty("repoId","Authorized alias.",true)
            .stringProperty("projectName","EDT project.",true).stringProperty("branch","Full authorized branch ref.",true)
            .stringProperty("remote","Configured remote name.",true).stringProperty("planId","Confirmed plan UUID.",true)
            .stringProperty("commitSha","Confirmed commit.",true).stringProperty("expectedRemote","Observed SHA or absent.",true).build();
    }
    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Request processed.",true)
            .stringProperty("status","published, conflict, unknown, denied or expired.").stringProperty("remote","Remote alias.")
            .stringProperty("branch","Destination ref.").stringProperty("commitSha","Requested SHA.")
            .stringProperty("observedSha","Observed remote SHA, all zeros for absent.").build();
    }
    @Override public String execute(Map<String,String> params)
    {
        String missing = JsonUtils.requireArguments(params,"repoId","projectName","branch","remote","planId","commitSha","expectedRemote");
        if (missing != null) { return missing; }
        try
        {
            return VerifiedPublication.publish(JsonUtils.extractStringArgument(params, "repoId"),
                JsonUtils.extractStringArgument(params, "projectName"), JsonUtils.extractStringArgument(params, "branch"),
                JsonUtils.extractStringArgument(params, "remote"), JsonUtils.extractStringArgument(params, "commitSha"),
                JsonUtils.extractStringArgument(params, "expectedRemote"),
                UUID.fromString(JsonUtils.extractStringArgument(params, "planId"))).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Invalid or unavailable publication.").toJson(); }
    }
}
