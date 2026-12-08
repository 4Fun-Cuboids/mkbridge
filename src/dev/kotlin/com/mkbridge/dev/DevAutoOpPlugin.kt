package com.mkbridge.dev

import org.bukkit.GameMode
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.plugin.java.JavaPlugin

/**
 * Dev-server-only helper plugin that grants operator status and sets Creative mode for every player who joins.
 */
class DevAutoOpPlugin : JavaPlugin(), Listener {

    override fun onEnable() {
        server.pluginManager.registerEvents(this, this)
        server.onlinePlayers.forEach(::preparePlayer)
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onPlayerJoin(event: PlayerJoinEvent) {
        preparePlayer(event.player)
    }

    private fun preparePlayer(player: Player) {
        if (!player.isOp) {
            player.isOp = true
            player.updateCommands()
        }
        if (player.gameMode != GameMode.CREATIVE) {
            player.gameMode = GameMode.CREATIVE
        }
    }
}
