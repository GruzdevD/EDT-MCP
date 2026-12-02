package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectCache;

/** Repository-scoped access to a single GitLab project resolver entry. */
public final class ManageProjectCacheTool implements IMcpTool
{
    public static final String NAME = "manage_project_cache";

    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override public String getDescription()
    {
        return "Read or update one authorized OpenSpec project cache entry.";
    }

    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object().stringProperty("repoId", "Authorized repository alias.", true)
            .stringProperty("projectName", "EDT project for the worktree.", true)
            .stringProperty("branch", "Checked-out authorized ref.", true)
            .stringProperty("projectKey", "GitLab project key in the resolver cache.", true)
            .enumProperty("operation", "Cache action.", true, "read", "update")
            .objectProperty("entry", "Typed patch with edtProject, route, smokeSubsystem, consumerConfigs, contractPages, or confluence.")
            .stringProperty("expectedRevision", "Current entry revision, or absent for first write.")
            .stringProperty("operationId", "Stable UUID for an update and its retries.")
            .stringProperty("runId", "Active owned run for an automatic update.")
            .stringProperty("ownerKey", "Original owner key for that run.").build();
    }

    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success", "Request processed.", true)
            .stringProperty("status", "Cache result.")
            .stringProperty("repoId", "Repository.").stringProperty("projectName", "EDT project.")
            .stringProperty("branch", "Authorized branch.").stringProperty("projectKey", "Resolver entry key.")
            .objectProperty("entry", "Normalized project cache entry.")
            .stringProperty("revision", "CAS revision bound to the route and key.")
            .stringProperty("digest", "SHA-256 of the canonical entry JSON.")
            .stringProperty("operationId", "Update receipt UUID.").build();
    }

    @Override public String execute(Map<String, String> params)
    {
        String missing = JsonUtils.requireArguments(params, "repoId", "projectName", "branch", "projectKey", "operation");
        if (missing != null) { return missing; }
        try
        {
            return ProjectCache.execute(new ProjectCache.Request(JsonUtils.extractStringArgument(params, "repoId"),
                JsonUtils.extractStringArgument(params, "projectName"), JsonUtils.extractStringArgument(params, "branch"),
                JsonUtils.extractStringArgument(params, "projectKey"), JsonUtils.extractStringArgument(params, "operation"),
                JsonUtils.extractStringArgument(params, "expectedRevision"), JsonUtils.extractStringArgument(params, "operationId"),
                JsonUtils.extractStringArgument(params, "entry"), JsonUtils.extractStringArgument(params, "ownerKey"),
                JsonUtils.extractStringArgument(params, "runId"))).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Project cache unavailable.").toJson(); }
    }
}
