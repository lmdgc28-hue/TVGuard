package com.kmdgc.c2guard;

/** Business-facing command execution abstraction; callers do not know whether ADB or Root is used. */
interface CommandExecutor {
    CommandTypes.CmdResult execute(CommandTypes.CommandRequest request);
}
