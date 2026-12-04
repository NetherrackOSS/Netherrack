package com.netherrack.server.command;

import com.netherrack.server.Netherrack;
import com.netherrack.server.entity.SnifferEntities;
import com.netherrack.server.player.Player;
import org.cloudburstmc.math.vector.Vector3f;

import java.util.List;
import java.util.Locale;

/**
 * summon &lt;entity&gt; [x y z] - spawns a mob. This is intentionally small for now: only
 * the sniffer is supported, as the first mob in Netherrack. Coordinates are feet position
 * and may be relative to the sender's position with "~".
 */
public class SummonCommand implements Command {

    private static final String USAGE = "/summon <entity> [x y z]";
    private static final String SNIFFER = "minecraft:sniffer";

    @Override
    public String getName() {
        return "summon";
    }

    @Override
    public List<List<CommandParameter>> getOverloads() {
        return List.of(
                List.of(CommandParameter.string("entity", false, "entityType")),
                List.of(CommandParameter.string("entity", false, "entityType"),
                        CommandParameter.coordinate("x", false, 'x'),
                        CommandParameter.coordinate("y", false, 'y'),
                        CommandParameter.coordinate("z", false, 'z')));
    }

    @Override
    public int getPermissionLevel() {
        return 2;
    }

    @Override
    public void execute(Netherrack server, CommandSender sender, String[] args) {
        if (args.length != 1 && args.length != 4) {
            sender.sendFailure("commands.generic.usage", USAGE);
            return;
        }

        String entity = args[0].toLowerCase(Locale.ROOT);
        if (!entity.contains(":")) {
            entity = "minecraft:" + entity;
        }
        if (!SNIFFER.equals(entity)) {
            sender.sendFailure("commands.summon.failed");
            return;
        }

        Vector3f position;
        if (args.length == 1) {
            Player player = sender.getPlayer();
            if (player == null) {
                sender.sendFailure("commands.generic.usage", USAGE);
                return;
            }
            position = player.getFeetPosition();
        } else {
            Player player = sender.getPlayer();
            Vector3f base = player != null ? player.getFeetPosition() : Vector3f.from(server.getWorld().getSpawn().getX() + 0.5,
                    server.getWorld().getSpawn().getY(), server.getWorld().getSpawn().getZ() + 0.5);
            Double x = axis(args[1], base.getX());
            Double y = axis(args[2], base.getY());
            Double z = axis(args[3], base.getZ());
            if (x == null || y == null || z == null) {
                sender.sendFailure("commands.generic.usage", USAGE);
                return;
            }
            position = Vector3f.from(x, y, z);
        }

        SnifferEntities sniffers = server.getSnifferEntities();
        if (sniffers == null) {
            sender.sendFailure("commands.summon.failed");
            return;
        }
        sniffers.spawn(position);
        Command.broadcastCommandMessage(server, sender, "commands.summon.success");
    }

    private static Double axis(String text, float current) {
        if (text.startsWith("~")) {
            String offset = text.substring(1);
            if (offset.isEmpty()) {
                return (double) current;
            }
            try {
                return current + Double.parseDouble(offset);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
