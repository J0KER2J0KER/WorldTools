package org.waste.of.time.storage.serializable

import net.minecraft.SharedConstants
import net.minecraft.nbt.*
import net.minecraft.server.world.ServerWorld
import net.minecraft.text.MutableText
import net.minecraft.util.Util
import net.minecraft.util.WorldSavePath
import net.minecraft.world.rule.GameRules
import net.minecraft.world.level.storage.LevelStorage.Session
import org.waste.of.time.Utils.toByte
import org.waste.of.time.WorldTools.DAT_EXTENSION
import org.waste.of.time.WorldTools.LOG
import org.waste.of.time.WorldTools.config
import org.waste.of.time.WorldTools.mc
import org.waste.of.time.config.WorldToolsConfig.World.WorldGenerator.GeneratorType
import org.waste.of.time.manager.CaptureManager
import org.waste.of.time.manager.CaptureManager.currentLevelName
import org.waste.of.time.manager.MessageManager
import org.waste.of.time.manager.MessageManager.translateHighlight
import org.waste.of.time.storage.CustomRegionBasedStorage
import org.waste.of.time.storage.Storeable
import java.io.File
import java.io.IOException

class LevelDataStoreable : Storeable() {
    override fun shouldStore() = config.general.capture.levelData

    override val verboseInfo: MutableText
        get() = translateHighlight(
            "worldtools.capture.saved.levelData",
            currentLevelName,
            "level${DAT_EXTENSION}"
        )

    override val anonymizedInfo: MutableText
        get() = verboseInfo

    /**
     * See [net.minecraft.world.level.storage.LevelStorage.Session.backupLevelDataFile]
     */
    override fun store(
        session: Session,
        cachedStorages: MutableMap<String, CustomRegionBasedStorage>
    ) {
        val resultingFile = session.getDirectory(WorldSavePath.ROOT).toFile()
        val dataNbt = serializeLevelData()
        // if we save an empty level.dat, clients will crash when opening the SP worlds screen
        if (dataNbt.isEmpty) throw RuntimeException("Failed to serialize level data")
        val levelNbt = NbtCompound().apply {
            put("Data", dataNbt)
        }

        try {
            val newFile = File.createTempFile("level", DAT_EXTENSION, resultingFile).toPath()
            NbtIo.writeCompressed(levelNbt, newFile)
            val backup = session.getDirectory(WorldSavePath.LEVEL_DAT_OLD)
            val current = session.getDirectory(WorldSavePath.LEVEL_DAT)
            Util.backupAndReplace(current, newFile, backup)
            LOG.info("Saved level data.")
        } catch (exception: IOException) {
            MessageManager.sendError(
                "worldtools.log.error.failed_to_save_level",
                resultingFile.path,
                exception.localizedMessage
            )
        }
    }

    /**
     * See [net.minecraft.world.level.LevelProperties.updateProperties]
     */
    private fun serializeLevelData() = NbtCompound().apply {
        val player = CaptureManager.lastPlayer ?: mc.player ?: return@apply

        mc.networkHandler?.brand?.let {
            put("ServerBrands", NbtList().apply {
                add(NbtString.of(it))
            })
        }

        putBoolean("WasModded", false)

        // skip removed features

        /*put("Version", NbtCompound().apply {
            putString("Name", SharedConstants.getGameVersion().name)
            putInt("Id", SharedConstants.getGameVersion().saveVersion.id)
            putBoolean("Snapshot", !SharedConstants.getGameVersion().isStable)
            putString("Series", SharedConstants.getGameVersion().saveVersion.series)
        })*/

        NbtHelper.putDataVersion(this)

        put("WorldGenSettings", generatorMockNbt())
        mc.networkHandler?.listedPlayerListEntries?.find {
            it.profile.id == player.uuid
        }?.let {
            putInt("GameType", it.gameMode.index)
        } ?: putInt("GameType", mc.interactionManager?.currentGameMode?.ordinal ?: 0)

        putInt("SpawnX", player.entityWorld.spawnPoint.pos.x)
        putInt("SpawnY", player.entityWorld.spawnPoint.pos.y)
        putInt("SpawnZ", player.entityWorld.spawnPoint.pos.z)
        putFloat("SpawnPitch", player.entityWorld.spawnPoint.pitch)
        putFloat("SpawnYaw", player.entityWorld.spawnPoint.yaw)
        putLong("Time", player.entityWorld.time)
        putLong("DayTime", player.entityWorld.timeOfDay)
        putLong("LastPlayed", System.currentTimeMillis())
        putString("LevelName", currentLevelName)
        putInt("version", 19133)
        putInt("clearWeatherTime", 0) // not sure
        putInt("rainTime", 0) // not sure
        putBoolean("raining", player.entityWorld.isRaining)
        putBoolean("thundering", player.entityWorld.isThundering)
        putBoolean("hardcore", player.entityWorld?.server?.isHardcore ?: false)
        putInt("thunderTime", 0) // not sure
        putBoolean("allowCommands", true) // not sure
        putBoolean("initialized", true) // not sure

        // WorldBorder serialization name changed across versions; write directly to a tag and merge
        /*val borderNbt = player.world.worldBorder.write()
        when (borderNbt) {
            is NbtCompound -> this.put("Border", borderNbt)
        }*/

        putByte("Difficulty", player.entityWorld.levelProperties.difficulty.id.toByte())
        putBoolean("DifficultyLocked", false) // not sure

        // GameRules
        val serverWorld = player.entityWorld as? net.minecraft.server.world.ServerWorld
        val rules = serverWorld?.gameRules?.genGameRules(serverWorld) ?: NbtCompound()
        put("GameRules", rules)

        // Minimal Player tag to spawn near captured area
        put("Player", NbtCompound().apply {
            put("Pos", NbtList().apply {
                add(NbtDouble.of(player.x))
                add(NbtDouble.of(player.y))
                add(NbtDouble.of(player.z))
            })
            put("Rotation", NbtList().apply {
                add(NbtFloat.of(player.yaw))
                add(NbtFloat.of(player.pitch))
            })
            remove("LastDeathLocation")
            putString("Dimension", "minecraft:${player.entityWorld.registryKey.value.path}")
        })

        put("DragonFight", NbtCompound()) // not sure
        put("CustomBossEvents", NbtCompound()) // not sure
        put("ScheduledEvents", NbtList()) // not sure
        putInt("WanderingTraderSpawnDelay", 0) // not sure
        putInt("WanderingTraderSpawnChance", 0) // not sure

        // skip wandering trader id
    }

    private fun GameRules.genGameRules(world: ServerWorld): NbtCompound {
        val nbt = NbtCompound()

        val featureSet = world.enabledFeatures
        GameRules.createCodec(featureSet)
            .encodeStart(NbtOps.INSTANCE, this)
            .resultOrPartial { error -> println("Failed to encode gamerules: $error") }
            .ifPresent { encoded ->
                if (encoded is NbtCompound) {
                    nbt.copyFrom(encoded)
                }
            }

        val setting = config.world.gameRules
        if (!setting.modifyGameRules) return nbt

        nbt.putString(GameRules.SPAWN_WARDENS.id.toString(), setting.doWardenSpawning.toString())
        nbt.putString(GameRules.SPREAD_VINES.id.toString(), setting.doVinesSpread.toString())
        nbt.putString(GameRules.DO_MOB_SPAWNING.id.toString(), setting.doMobSpawning.toString())
        nbt.putString(GameRules.ADVANCE_TIME.id.toString(), setting.doDaylightCycle.toString())
        nbt.putString(GameRules.KEEP_INVENTORY.id.toString(), setting.keepInventory.toString())
        nbt.putString(GameRules.DO_MOB_GRIEFING.id.toString(), setting.doMobGriefing.toString())
        nbt.putString(GameRules.SPAWN_WANDERING_TRADERS.id.toString(), setting.doTraderSpawning.toString())
        nbt.putString(GameRules.SPAWN_PATROLS.id.toString(), setting.doPatrolSpawning.toString())
        nbt.putString(GameRules.ADVANCE_WEATHER.id.toString(), setting.doWeatherCycle.toString())

        return nbt
    }


    private fun generatorMockNbt() = NbtCompound().apply {
        putByte("bonus_chest", config.world.worldGenerator.bonusChest.toByte())
        putLong("seed", config.world.worldGenerator.seed)
        putByte("generate_features", config.world.worldGenerator.generateFeatures.toByte())

        put("dimensions", NbtCompound().apply {
            CaptureManager.lastWorldKeys.forEach { key ->
                put("minecraft:${key.value.path}", NbtCompound().apply {
                    put("generator", generateGenerator(key.value.path))

                    when (key.value.path) {
                        "the_nether" -> {
                            putString("type", "minecraft:the_nether")
                        }
                        "the_end" -> {
                            putString("type", "minecraft:the_end")
                        }
                        else -> {
                            putString("type", "minecraft:overworld")
                        }
                    }
                })
            }
        })
    }

    private fun generateGenerator(path: String) = NbtCompound().apply {
        when (config.world.worldGenerator.type) {
            GeneratorType.VOID -> voidGenerator()
            GeneratorType.DEFAULT -> defaultGenerator(path)
            GeneratorType.FLAT -> flatGenerator()
        }
    }

    private fun NbtCompound.voidGenerator() {
        put("settings", NbtCompound().apply {
            putByte("features", 1)
            putString("biome", "minecraft:the_void")
            put("layers", NbtList().apply {
                add(NbtCompound().apply {
                    putString("block", "minecraft:air")
                    putInt("height", 1)
                })
            })
            put("structure_overrides", NbtList())
            putByte("lakes", 0)
        })
        putString("type", "minecraft:flat")
    }

    private fun NbtCompound.defaultGenerator(path: String) {
        when (path) {
            "the_nether" -> {
                put("biome_source", NbtCompound().apply {
                    putString("preset", "minecraft:nether")
                    putString("type", "minecraft:multi_noise")
                })
                putString("settings", "minecraft:nether")
                putString("type", "minecraft:noise")
            }
            "the_end" -> {
                put("biome_source", NbtCompound().apply {
                    putString("type", "minecraft:the_end")
                })
                putString("settings", "minecraft:end")
                putString("type", "minecraft:noise")
            }
            else -> {
                put("biome_source", NbtCompound().apply {
                    putString("preset", "minecraft:overworld")
                    putString("type", "minecraft:multi_noise")
                })
                putString("settings", "minecraft:overworld")
                putString("type", "minecraft:noise")
            }
        }
    }

    private fun NbtCompound.flatGenerator() {
        put("settings", NbtCompound().apply {
            putString("biome", "minecraft:plains")
            putByte("features", 0)
            putByte("lakes", 0)
            put("layers", NbtList().apply {
                add(NbtCompound().apply {
                    putString("block", "minecraft:bedrock")
                    putInt("height", 1)
                })
                add(NbtCompound().apply {
                    putString("block", "minecraft:dirt")
                    putInt("height", 2)
                })
                add(NbtCompound().apply {
                    putString("block", "minecraft:grass_block")
                    putInt("height", 1)
                })
            })
            put("structure_overrides", NbtList().apply {
                add(NbtString.of("minecraft:strongholds"))
                add(NbtString.of("minecraft:villages"))
            })
        })
        putString("type", "minecraft:flat")
    }
}
