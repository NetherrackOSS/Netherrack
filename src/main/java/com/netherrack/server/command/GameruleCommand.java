package com.netherrack.server.command;

import com.netherrack.server.Netherrack;
import com.netherrack.server.world.GameRule;
import com.netherrack.server.world.World;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * gamerule [rule] [value] - shows a rule or changes it for the current world.
 * The first rule is Bedrock's keepInventory, which starts off so deaths still drop items.
 */
public class GameruleCommand implements Command {

    private static final String USAGE = "/gamerule <rule> [value]";

    @Override
    public String getName() {
        return "gamerule";
    }

    @Override
    public List<List<CommandParameter>> getOverloads() {
        List<String> rules = Arrays.stream(GameRule.values())
                .map(rule -> rule.getName().toLowerCase(Locale.ROOT))
                .toList();
        return List.of(List.of(
                CommandParameter.choice("rule", false, "GameRule", rules),
                CommandParameter.choice("value", true, "Boolean", List.of("true", "false"))));
    }

    @Override
    public int getPermissionLevel() {
        return 2;
    }

    @Override
    public void execute(Netherrack server, CommandSender sender, String[] args) {
        if (args.length == 0 || args.length > 2) {
            sender.sendFailure("commands.generic.usage", USAGE);
            return;
        }
        GameRule rule = GameRule.parse(args[0]);
        if (rule == null) {
            sender.sendFailure("commands.gamerule.unknown", args[0]);
            return;
        }
        World world = server.getWorld();
        if (world == null) {
            sender.sendFailure("commands.generic.exception");
            return;
        }
        if (args.length == 1) {
            sender.sendSuccess("commands.gamerule.query", rule.getName(),
                    String.valueOf(world.getGameRule(rule)));
            return;
        }
        Boolean value = parseBoolean(args[1]);
        if (value == null) {
            sender.sendFailure("commands.gamerule.invalid", rule.getName(), args[1]);
            return;
        }
        world.setGameRule(rule, value);
        Command.broadcastCommandMessage(server, sender, "commands.gamerule.success",
                rule.getName(), String.valueOf(value));
    }

    /** Nukkit accepts true/1 and false/0 for boolean rules, regardless of case. */
    private static Boolean parseBoolean(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "true", "1" -> true;
            case "false", "0" -> false;
            default -> null;
        };
    }
}
