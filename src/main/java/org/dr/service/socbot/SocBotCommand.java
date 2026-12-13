package org.dr.service.socbot;

/**
 * Command Pattern abstraction for {@code @system_bot} interactive admin commands (SRP / OCP).
 * Adding a new command only requires registering a new {@link SocBotCommand} bean.
 */
public interface SocBotCommand {

    boolean supports(SocBotCommandContext context);

    void execute(SocBotCommandContext context);
}
