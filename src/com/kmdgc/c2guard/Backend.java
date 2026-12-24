package com.kmdgc.c2guard;

import java.util.List;

/** Unified privileged backend contract. Capability probing precedes command selection. */
interface Backend extends CommandExecutor {
    String id();
    CommandTypes.Capabilities probe(boolean force);
    boolean supports(CommandTypes.Op op);

    default List<CommandTypes.CmdResult> executeBatch(List<CommandTypes.CommandRequest> requests) {
        List<CommandTypes.CmdResult> out = new java.util.ArrayList<>();
        if (requests != null) for (CommandTypes.CommandRequest r : requests) out.add(execute(r));
        return out;
    }

    /** Immediately stops active work and prevents subsequent executions. */
    void cancelActive();
}
