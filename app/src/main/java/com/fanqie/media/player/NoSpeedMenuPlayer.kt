package com.fanqie.media.player
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
@UnstableApi
class NoSpeedMenuPlayer(player: Player) : ForwardingPlayer(player) {
    private val commandsWithoutSpeed: Player.Commands = player.availableCommands.buildUpon().remove(Player.COMMAND_SET_SPEED_AND_PITCH).build()
    override fun getAvailableCommands(): Player.Commands = commandsWithoutSpeed
    override fun isCommandAvailable(command: Int): Boolean = command != Player.COMMAND_SET_SPEED_AND_PITCH && super.isCommandAvailable(command)
}
