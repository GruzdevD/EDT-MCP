package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.util.Set;

/** The closed set of committee suffixes in the design commit protocol. */
final class OpenSpecDesign
{
    private static final Set<String> REASONS = Set.of(
        "committee not-required", "confluence page + committee required", "committee approved");

    private OpenSpecDesign() { }

    static String message(String prefix, String change, String reason) throws IOException
    {
        if (reason != null && !REASONS.contains(reason))
        {
            throw new IOException("Invalid committee reason for a design commit.");
        }
        return prefix + "design " + change + (reason == null ? "" : ": " + reason);
    }
}
