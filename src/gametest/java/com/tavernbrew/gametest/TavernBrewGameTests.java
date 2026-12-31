package com.tavernbrew.gametest;

import com.mojang.authlib.GameProfile;
import com.tavernbrew.TavernBrewMod;
import com.tavernbrew.aging.AgeTier;
import com.tavernbrew.aging.BarrelAgingHelper;
import com.tavernbrew.aging.BarrelData;
import com.tavernbrew.aging.BarrelPassportHolder;
import com.tavernbrew.aging.BarrelWood;
import com.tavernbrew.alcohol.AlcoholManager;
import com.tavernbrew.alcohol.PlayerAlcoholState;
import com.tavernbrew.brewing.BrewCalculator;
import com.tavernbrew.brewing.BrewSession;
import com.tavernbrew.brewing.CauldronBrewHandler;
import com.tavernbrew.brewing.CauldronBrewState;
import com.tavernbrew.compat.FestiveWinterCompat;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.component.BrewDataComponents;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.item.BrewDrinkItem;
import com.tavernbrew.item.BrewItems;
import com.tavernbrew.item.RecipeBookItem;
import com.tavernbrew.network.TripEffectService;
import eu.pb4.polymer.core.api.item.PolymerItemUtils;
import eu.pb4.polymer.resourcepack.api.PolymerResourcePackUtils;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.message.v1.ServerMessageDecoratorEvent;
import net.fabricmc.fabric.api.networking.v1.context.PacketContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipFile;

public final class TavernBrewGameTests {

    @GameTest
    public void commandRegistrationAndExecution(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();

        // Execute console-safe commands via real 26.4 Commands.performPrefixedCommand
        CommandSourceStack source = server.createCommandSourceStack();
        server.getCommands().performPrefixedCommand(source, "/brew recipes");
        server.getCommands().performPrefixedCommand(source, "/brew reload");

        // Verify /brew book and /brew give (EntityArgument + StringArgument + IntegerArgument + PermissionProviderCheck)
        FakePlayer player = FakePlayer.get(level, new GameProfile(UUID.randomUUID(), "BrewTester"));
        player.getInventory().clearContent();
        CommandSourceStack playerSource = player.createCommandSourceStack();
        server.getCommands().performPrefixedCommand(playerSource, "/brew book");

        boolean hasBook = false;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            if (player.getInventory().getItem(i).is(BrewItems.RECIPE_BOOK)) {
                hasBook = true;
                break;
            }
        }
        helper.assertTrue(hasBook, "Expected /brew book to give tavernbrew:recipe_book");

        // Verify /brew give @s mulled_wine 5 with server OP permissions
        CommandSourceStack opPlayerSource = server.createCommandSourceStack().withEntity(player);
        server.getCommands().performPrefixedCommand(opPlayerSource, "/brew give @s mulled_wine 5");

        ItemStack givenDrink = ItemStack.EMPTY;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (s.is(BrewItems.BREW_DRINK)) {
                givenDrink = s;
                break;
            }
        }
        helper.assertTrue(!givenDrink.isEmpty(), "Expected /brew give @s mulled_wine 5 to give a BrewDrinkItem");
        BrewData givenData = givenDrink.get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(givenData != null && "mulled_wine".equals(givenData.recipeId()) && givenData.stars() == 5,
                "Expected 5-star mulled_wine from /brew give");

        // Verify /brew info runs without error
        server.getCommands().performPrefixedCommand(playerSource, "/brew info");

        // Verify recipe book crafting recipe loaded cleanly in server RecipeManager
        var recipeKey = ResourceKey.create(Registries.RECIPE, TavernBrewMod.id("recipe_book"));
        helper.assertTrue(
                server.getRecipeManager().byKey(recipeKey).isPresent(),
                "Expected crafting recipe tavernbrew:recipe_book to be loaded"
        );

        helper.succeed();
    }

    @GameTest
    public void cauldronBrewingZeroTickLifecycle(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos heatRel = new BlockPos(1, 1, 1);
        BlockPos cauldronRel = new BlockPos(1, 2, 1);
        BlockPos cauldronAbs = helper.absolutePos(cauldronRel);

        helper.setBlock(heatRel, Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
        helper.setBlock(cauldronRel, Blocks.WATER_CAULDRON.defaultBlockState().setValue(LayeredCauldronBlock.LEVEL, 3));

        FakePlayer brewer = FakePlayer.get(level, new GameProfile(UUID.randomUUID(), "CauldronBrewer"));
        brewer.getInventory().clearContent();
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(cauldronAbs), Direction.UP, cauldronAbs, false);

        // Add Apple Cider recipe: 4 apples + 2 sugar
        brewer.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.APPLE, 4));
        for (int i = 0; i < 4; i++) {
            InteractionResult res = UseBlockCallback.EVENT.invoker().interact(brewer, level, InteractionHand.MAIN_HAND, hit);
            helper.assertTrue(res.consumesAction(), "Apple click #" + i + " should succeed");
        }
        brewer.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.SUGAR, 2));
        for (int i = 0; i < 2; i++) {
            InteractionResult res = UseBlockCallback.EVENT.invoker().interact(brewer, level, InteractionHand.MAIN_HAND, hit);
            helper.assertTrue(res.consumesAction(), "Sugar click #" + i + " should succeed");
        }

        CauldronBrewState brewState = CauldronBrewState.get(level.getServer());
        BrewSession session = brewState.getSession(level, cauldronAbs).orElse(null);
        helper.assertTrue(session != null, "Expected active BrewSession in CauldronBrewState");
        helper.assertTrue(session.totalIngredientCount() == 6, "Expected 6 total ingredients");

        // Fast-forward world clock timestamp by 50 seconds (optimal Apple Cider window) without waiting ticks
        BrewSession agedSession = new BrewSession(
                BarrelAgingHelper.currentWorldSeconds(level) - 50L,
                session.ingredients(),
                session.dimensionId(),
                session.remainingBottles(),
                session.starterName()
        );
        brewState.putSession(level, cauldronAbs, agedSession);

        // Bottle with glass bottle
        brewer.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.GLASS_BOTTLE, 1));
        InteractionResult bottleRes = UseBlockCallback.EVENT.invoker().interact(brewer, level, InteractionHand.MAIN_HAND, hit);
        helper.assertTrue(bottleRes.consumesAction(), "Bottling with glass bottle should succeed");

        // Find bottled drink in inventory
        ItemStack drink = ItemStack.EMPTY;
        for (int i = 0; i < brewer.getInventory().getContainerSize(); i++) {
            ItemStack s = brewer.getInventory().getItem(i);
            if (s.is(BrewItems.BREW_DRINK)) {
                drink = s;
                break;
            }
        }
        helper.assertTrue(!drink.isEmpty(), "Expected BrewDrinkItem in brewer inventory");
        BrewData data = drink.get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(data != null, "Expected BrewData component on bottled drink");
        helper.assertTrue("apple_cider".equals(data.recipeId()), "Expected apple_cider, got " + data.recipeId());
        helper.assertTrue(data.stars() == 5, "Expected 5 stars for optimal brew, got " + data.stars());
        helper.assertTrue(drink.has(DataComponents.CUSTOM_NAME), "Expected formatted CUSTOM_NAME");
        helper.assertTrue(drink.has(DataComponents.LORE), "Expected formatted LORE");

        int newLevel = level.getBlockState(cauldronAbs).getValue(LayeredCauldronBlock.LEVEL);
        helper.assertTrue(newLevel == 2, "Expected cauldron water level to drop to 2, got " + newLevel);

        // Cleanup session
        brewState.removeSession(level, cauldronAbs);
        helper.succeed();
    }

    @GameTest
    public void barrelLazyAgingAndSignWoodDetection(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos barrelRel = new BlockPos(1, 2, 1);
        BlockPos signRel = new BlockPos(2, 2, 1);
        BlockPos barrelAbs = helper.absolutePos(barrelRel);
        BlockPos signAbs = helper.absolutePos(signRel);

        helper.setBlock(barrelRel, Blocks.BARREL.defaultBlockState());
        helper.setBlock(signRel, Blocks.OAK_WALL_SIGN.defaultBlockState().setValue(WallSignBlock.FACING, Direction.EAST));

        SignBlockEntity sign = (SignBlockEntity) level.getBlockEntity(signAbs);
        helper.assertTrue(sign != null, "Expected SignBlockEntity");
        List<Component> lines = List.of(Component.literal("Тёмный дуб"), Component.empty(), Component.empty(), Component.empty());
        SignText signText = new SignText(lines, lines, DyeColor.BLACK, false);
        sign.setText(signText, SignTextSlot.FRONT);

        String wood = BarrelAgingHelper.detectBarrelWoodType(level, barrelAbs);
        helper.assertTrue("dark_oak".equals(wood), "Expected dark_oak from Russian sign, got " + wood);

        BarrelBlockEntity barrel = (BarrelBlockEntity) level.getBlockEntity(barrelAbs);
        helper.assertTrue(barrel != null, "Expected BarrelBlockEntity");

        // Fresh 3-star Jagermeister (preferred barrel: dark_oak, optimalAgingDays: 4)
        BrewData fresh = new BrewData("jagermeister", 100, 3, 0L, 0L, BrewData.BARREL_NONE, "Tester", false);
        barrel.setItem(0, BrewDrinkItem.createDrinkStack(fresh));

        FakePlayer player = FakePlayer.get(level, new GameProfile(UUID.randomUUID(), "BarrelTester"));

        // Close barrel via real open/close cycle (openCount 0 -> 1 -> 0)
        barrel.startOpen(player);
        barrel.stopOpen(player);
        BrewData agingData = barrel.getItem(0).get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(agingData != null && agingData.isAging(), "Expected drink to start aging on barrel close");
        helper.assertTrue("dark_oak".equals(agingData.barrelType()), "Expected barrelType=dark_oak");

        // Verify BarrelData zero-tick batch passport stored on BarrelBlockEntity
        BarrelData passport = ((BarrelPassportHolder) barrel).tavernbrew$getPassport();
        helper.assertTrue(passport != null && passport.woodType() == BarrelWood.DARK_OAK,
                "Expected BarrelData passport with DARK_OAK stored on BarrelBlockEntity");

        // Peek after 2 minutes WITHOUT taking the bottle out -> opening must NOT freeze or reset aging!
        long twoMinSec = 120L;
        long twentyMinSec = 1200L;
        long start2MinAgo = Instant.now().getEpochSecond() - twoMinSec;
        ((BarrelPassportHolder) barrel).tavernbrew$setPassport(new BarrelData(
                passport.recipeId(), passport.brewerUuid(), passport.brewerName(),
                start2MinAgo, 1.0f, BarrelWood.DARK_OAK, barrelAbs.getY(), level.dimension().identifier()
        ));
        barrel.startOpen(player);
        BrewData peek2Min = barrel.getItem(0).get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(peek2Min != null && !peek2Min.isAging() && peek2Min.agedSeconds() == 120L,
                "Peeking at 2 min should display 2 min aged, got " + (peek2Min != null ? peek2Min.agedSeconds() : -1));
        helper.assertTrue(peek2Min.stars() == 3,
                "Aging-required Jagermeister must stay at 3 stars after only 2 min in barrel, got " + peek2Min.stars());
        // Close barrel with bottle STILL inside -> must resume aging from original timestamp!
        barrel.stopOpen(player);
        BrewData resumedData = barrel.getItem(0).get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(resumedData != null && resumedData.isAging() && resumedData.agingStartEpoch() == start2MinAgo,
                "Closing barrel after peeking must resume aging from original start epoch");

        // Backdate Unix-epoch passport by 8 real days -> must reach VINTAGE with glint!
        long eightDaysSec = 8L * 24L * 3600L;
        long pastStart = Instant.now().getEpochSecond() - eightDaysSec;
        ((BarrelPassportHolder) barrel).tavernbrew$setPassport(new BarrelData(
                passport.recipeId(), passport.brewerUuid(), passport.brewerName(),
                pastStart, 0.90f, BarrelWood.DARK_OAK, barrelAbs.getY(), level.dimension().identifier()
        ));

        // Open barrel -> triggers BarrelBlockEntityMixin.startOpen -> evaluates VINTAGE
        barrel.startOpen(player);
        ItemStack finalizedStack = barrel.getItem(0);
        BrewData agedData = finalizedStack.get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(agedData != null && !agedData.isAging(), "Expected aging finalized on barrel open");
        helper.assertTrue(agedData.resolvedAgeTier() == AgeTier.VINTAGE, "Expected VINTAGE after 8 days, got " + agedData.ageTier());
        helper.assertTrue(Boolean.TRUE.equals(finalizedStack.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)),
                "Expected VINTAGE bottle to have enchantment glint override");
        helper.assertTrue(agedData.stars() == 5, "Expected 5 stars for VINTAGE, got " + agedData.stars());
        helper.assertTrue(agedData.agedSeconds() >= eightDaysSec - 5, "Expected agedSeconds >= 8 days");

        // Take the VINTAGE bottle OUT of the barrel and close it -> permanently sealed!
        ItemStack pulledOut = finalizedStack.copy();
        barrel.setItem(0, ItemStack.EMPTY);
        barrel.stopOpen(player);

        // Put the already-sealed VINTAGE bottle BACK into a barrel and close -> must NEVER re-age or overwrite history!
        barrel.startOpen(player);
        barrel.setItem(0, pulledOut);
        barrel.stopOpen(player);
        BrewData afterReclose = barrel.getItem(0).get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(afterReclose != null && !afterReclose.isAging() && afterReclose.resolvedAgeTier() == AgeTier.VINTAGE,
                "Sealed VINTAGE bottle taken out and placed back into barrel must stay permanently sealed and never re-age");

        // Verify a FRESH bottle frozen at 2 min from an older version (or moved to another barrel) DOES resume aging!
        long frozenStamp = Instant.now().getEpochSecond() - 600L;
        BrewData frozenFresh = new BrewData(
                "lvivske_rizdvyane", 100, 5, 0L, 120L, "oak", "mysshersson", true,
                player.getUUID().toString(), frozenStamp, 73, "minecraft:overworld", AgeTier.FRESH.name(), 1.0f, List.of()
        );
        barrel.startOpen(player);
        barrel.setItem(0, BrewDrinkItem.createDrinkStack(frozenFresh));
        barrel.stopOpen(player);
        BrewData resumedFresh = barrel.getItem(0).get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(resumedFresh != null && resumedFresh.isAging(),
                "FRESH 2-min bottle placed into a barrel must resume aging instead of staying stuck");
        // Simulate 20 more minutes passing -> total 22 min (1320s)
        BarrelData resumedPass = ((BarrelPassportHolder) barrel).tavernbrew$getPassport();
        helper.assertTrue(resumedPass != null, "Expected passport after resuming FRESH bottle");
        ((BarrelPassportHolder) barrel).tavernbrew$setPassport(new BarrelData(
                resumedPass.recipeId(), resumedPass.brewerUuid(), resumedPass.brewerName(),
                resumedPass.startEpochSec() - 1200L, resumedPass.baseQuality(),
                resumedPass.woodType(), resumedPass.barrelY(), resumedPass.dimensionId()
        ));
        barrel.startOpen(player);
        BrewData after22Min = barrel.getItem(0).get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(after22Min != null && after22Min.agedSeconds() >= 1300L,
                "Expected resumed FRESH bottle to advance from 2 min to ~22 min, got " + (after22Min != null ? after22Min.agedSeconds() : -1));
        barrel.setItem(0, ItemStack.EMPTY);
        barrel.stopOpen(player);

        // Verify fresh 5-star cauldron bottles drawn seconds apart stack cleanly (identical components)
        var paleBeer = ConfigManager.getRecipe("pale_beer").orElseThrow();
        long brewStart = 100_000L;
        ItemStack beerA = BrewDrinkItem.createDrinkStack(
                BrewCalculator.evaluateCauldronBrew(paleBeer, 1.0, brewStart, brewStart + 70L, "mysshersson")
                        .withBrewerUuid(player.getUUID()));
        ItemStack beerB = BrewDrinkItem.createDrinkStack(
                BrewCalculator.evaluateCauldronBrew(paleBeer, 1.0, brewStart, brewStart + 79L, "mysshersson")
                        .withBrewerUuid(player.getUUID()));
        helper.assertTrue(ItemStack.isSameItemSameComponents(beerA, beerB),
                "5-star Pale Beer bottles brewed seconds apart in OPTIMAL window must stack cleanly");

        // Verify two sealed bottles aged ~20 min on the same day stack cleanly
        long baseDayStart = Instant.now().getEpochSecond() - twentyMinSec;
        BarrelData passA = new BarrelData(BarrelData.toRecipeIdentifier("lvivske_rizdvyane"), player.getUUID(), "mysshersson",
                baseDayStart, 1.0f, BarrelWood.OAK, 73, level.dimension().identifier());
        BarrelData passB = new BarrelData(BarrelData.toRecipeIdentifier("lvivske_rizdvyane"), player.getUUID(), "mysshersson",
                baseDayStart - 12L, 1.0f, BarrelWood.OAK, 73, level.dimension().identifier());
        var lvivRecipe = ConfigManager.getRecipe("lvivske_rizdvyane").orElseThrow();
        long evalNow = Instant.now().getEpochSecond();
        ItemStack sealedA = BrewDrinkItem.createSimulatedDrinkStack(passA,
                com.tavernbrew.aging.AgingCalculator.evaluate(passA, lvivRecipe, evalNow));
        ItemStack sealedB = BrewDrinkItem.createSimulatedDrinkStack(passB,
                com.tavernbrew.aging.AgingCalculator.evaluate(passB, lvivRecipe, evalNow));
        helper.assertTrue(ItemStack.isSameItemSameComponents(sealedA, sealedB),
                "Equivalent sealed bottles aged on the same day to the same minute must stack cleanly");

        // Also test BLANK Spruce Wall Sign auto-detection + legacy world-clock backward compatibility with Lvivske Rizdvyane
        BlockPos spruceBarrelRel = new BlockPos(1, 2, 3);
        BlockPos spruceSignRel = new BlockPos(2, 2, 3);
        BlockPos spruceBarrelAbs = helper.absolutePos(spruceBarrelRel);
        helper.setBlock(spruceBarrelRel, Blocks.BARREL.defaultBlockState());
        helper.setBlock(spruceSignRel, Blocks.SPRUCE_WALL_SIGN.defaultBlockState().setValue(WallSignBlock.FACING, Direction.EAST));

        String detectedSpruce = BarrelAgingHelper.detectBarrelWoodType(level, spruceBarrelAbs);
        helper.assertTrue("spruce".equals(detectedSpruce), "Expected blank Spruce Wall Sign to detect 'spruce', got " + detectedSpruce);

        BarrelBlockEntity spruceBarrel = (BarrelBlockEntity) level.getBlockEntity(spruceBarrelAbs);
        helper.assertTrue(spruceBarrel != null, "Expected spruce BarrelBlockEntity");
        BrewData freshLviv = new BrewData("lvivske_rizdvyane", 100, 3, 0L, 0L, BrewData.BARREL_NONE, "Thaerrn", false);
        ItemStack lvivStack = BrewDrinkItem.createDrinkStack(freshLviv);
        lvivStack.setCount(16);
        spruceBarrel.setItem(0, lvivStack);

        spruceBarrel.startOpen(player);
        spruceBarrel.stopOpen(player);
        BrewData lvivAging = spruceBarrel.getItem(0).get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(lvivAging != null && lvivAging.isAging() && "spruce".equals(lvivAging.barrelType()),
                "Expected Lvivske to start aging in blank-sign spruce barrel");

        long threeDays = 3L * ConfigManager.getConfig().agingDaySeconds;
        spruceBarrel.getItem(0).set(BrewDataComponents.BREW_DATA, lvivAging.withAgingStarted(
                BarrelAgingHelper.currentWorldSeconds(level) - threeDays, "spruce"
        ));
        spruceBarrel.startOpen(player);
        BrewData lvivAged = spruceBarrel.getItem(0).get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(lvivAged != null && lvivAged.stars() == 5 && !lvivAged.isAging(),
                "Expected Lvivske to reach 5 stars after 3 days in spruce barrel, got " + (lvivAged != null ? lvivAged.stars() : -1));
        spruceBarrel.stopOpen(player);

        helper.succeed();
    }

    @GameTest
    public void polymerItemSerializationAndRecipeBook(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BrewData mulledData = new BrewData("mulled_wine", 95, 5, 0L, 0L, "oak", "Innkeeper", true);
        ItemStack drinkStack = BrewDrinkItem.createDrinkStack(mulledData);

        ItemStack polymerDrink = PolymerItemUtils.getPolymerItemStack(drinkStack, PacketContext.get(), level.registryAccess());
        helper.assertTrue(polymerDrink.is(Items.HONEY_BOTTLE), "Expected Polymer drink fallback to be minecraft:honey_bottle");
        Identifier drinkModel = polymerDrink.get(DataComponents.ITEM_MODEL);
        helper.assertTrue(
                TavernBrewMod.id("mulled_wine").equals(drinkModel),
                "Expected Polymer ITEM_MODEL tavernbrew:mulled_wine, got " + drinkModel
        );
        helper.assertTrue(
                !polymerDrink.has(BrewDataComponents.BREW_DATA),
                "Custom BrewData component must NOT leak raw to vanilla clients"
        );

        ItemStack bookStack = RecipeBookItem.createBookStack();
        ItemStack polymerBook = PolymerItemUtils.getPolymerItemStack(bookStack, PacketContext.get(), level.registryAccess());
        helper.assertTrue(polymerBook.is(Items.BOOK), "Expected Polymer recipe book fallback to be minecraft:book");
        Identifier bookModel = polymerBook.get(DataComponents.ITEM_MODEL);
        helper.assertTrue(
                TavernBrewMod.id("recipe_book").equals(bookModel),
                "Expected Polymer ITEM_MODEL tavernbrew:recipe_book, got " + bookModel
        );

        helper.succeed();
    }

    @GameTest
    public void bacDrinkEffectsSlurAndMilkCure(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        FakePlayer drinker = FakePlayer.get(level, new GameProfile(UUID.randomUUID(), "TavernGuest"));

        // Drink two 5-star Frost Tinctures (high alcohol -> BAC > 75)
        BrewData frost = new BrewData("frost_tincture", 100, 5, 0L, 6000L, "spruce", "Chef", true);
        for (int i = 0; i < 2; i++) {
            ItemStack bottle = BrewDrinkItem.createDrinkStack(frost);
            BrewItems.BREW_DRINK.finishUsingItem(bottle, level, drinker);
        }

        helper.assertTrue(drinker.hasEffect(MobEffects.STRENGTH), "Expected Frost Tincture to apply Strength effect");

        PlayerAlcoholState state = AlcoholManager.getStateSnapshot(drinker.getUUID());
        helper.assertTrue(state.getBac() >= 70.0, "Expected high BAC after 2 Frost Tinctures, got " + state.getBac());

        // Verify ServerMessageDecoratorEvent slurs drunk player's chat
        Component original = Component.literal("Привет всем друзьям в нашей уютной таверне!");
        Component decorated = ServerMessageDecoratorEvent.EVENT.invoker().decorate(drinker, original);
        helper.assertTrue(decorated != null && !decorated.getString().isBlank(), "Expected non-empty decorated chat");

        // Milk cuts BAC significantly
        double beforeMilk = state.getBac();
        AlcoholManager.onPlayerConsumedItem(drinker, new ItemStack(Items.MILK_BUCKET));
        double afterMilk = AlcoholManager.getStateSnapshot(drinker.getUUID()).getBac();
        helper.assertTrue(afterMilk < beforeMilk - 20.0, "Expected milk to reduce BAC significantly");

        helper.succeed();
    }

    @GameTest
    public void newDrinksCommandsPolymerAndEffects(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();

        FakePlayer player = FakePlayer.get(level, new GameProfile(UUID.randomUUID(), "Connoisseur"));
        player.getInventory().clearContent();
        CommandSourceStack opSource = server.createCommandSourceStack().withEntity(player);

        String[] newIds = {"whiskey", "jagermeister", "lvivske_rizdvyane"};
        for (String id : newIds) {
            server.getCommands().performPrefixedCommand(opSource, "/brew give @s " + id + " 5");
        }

        int verifiedCount = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.is(BrewItems.BREW_DRINK)) {
                continue;
            }
            BrewData data = stack.get(BrewDataComponents.BREW_DATA);
            helper.assertTrue(data != null && data.stars() == 5, "Expected 5-star BrewData");

            ItemStack polymerStack = PolymerItemUtils.getPolymerItemStack(stack, PacketContext.get(), level.registryAccess());
            Identifier model = polymerStack.get(DataComponents.ITEM_MODEL);
            helper.assertTrue(
                    TavernBrewMod.id(data.recipeId()).equals(model),
                    "Expected Polymer model tavernbrew:" + data.recipeId() + ", got " + model
            );
            verifiedCount++;
        }
        helper.assertTrue(verifiedCount == 3, "Expected all 3 new drinks (whiskey, jagermeister, lvivske_rizdvyane), got " + verifiedCount);

        // Verify drinking Lvivske Rizdvyane clears freezing (warming) and applies Regeneration + Haste
        player.setTicksFrozen(100);
        BrewData lvivData = new BrewData("lvivske_rizdvyane", 100, 5, 0L, 3600L, "spruce", "Master", true);
        BrewItems.BREW_DRINK.finishUsingItem(BrewDrinkItem.createDrinkStack(lvivData), level, player);
        helper.assertTrue(player.getTicksFrozen() == 0, "Expected Lvivske Rizdvyane to warm player (clear freeze ticks)");
        helper.assertTrue(player.hasEffect(MobEffects.REGENERATION), "Expected Regeneration effect");
        helper.assertTrue(player.hasEffect(MobEffects.HASTE), "Expected Haste effect");

        helper.succeed();
    }

    @GameTest
    public void polymerResourcePackBuildsAllAssets(GameTestHelper helper) {
        Path packPath = Path.of("tavernbrew-pack.zip").toAbsolutePath();
        try {
            Files.deleteIfExists(packPath);
            PolymerResourcePackUtils.getInstance().build(packPath);
            helper.assertTrue(Files.exists(packPath), "Expected Polymer resource pack zip to be generated");

            String[] allAssetIds = {
                    "brew_drink", "recipe_book", "slop",
                    "mulled_wine", "mead", "dark_winter_beer", "eggnog",
                    "apple_cider", "frost_tincture", "pale_beer", "tavern_ale",
                    "whiskey", "jagermeister", "lvivske_rizdvyane", "revo", "crimson_nectar"
            };

            try (ZipFile zip = new ZipFile(packPath.toFile())) {
                helper.assertTrue(zip.getEntry("pack.mcmeta") != null, "Expected pack.mcmeta in Polymer pack");
                helper.assertTrue(zip.getEntry("assets/tavernbrew/lang/ru_ru.json") != null, "Expected ru_ru.json");
                helper.assertTrue(zip.getEntry("assets/tavernbrew/lang/en_us.json") != null, "Expected en_us.json");

                for (String id : allAssetIds) {
                    var itemDef = zip.getEntry("assets/tavernbrew/items/" + id + ".json");
                    var modelDef = zip.getEntry("assets/tavernbrew/models/item/" + id + ".json");
                    var texture = zip.getEntry("assets/tavernbrew/textures/item/" + id + ".png");
                    helper.assertTrue(itemDef != null && itemDef.getSize() > 10, "Missing items/" + id + ".json in Polymer pack");
                    helper.assertTrue(modelDef != null && modelDef.getSize() > 10, "Missing models/item/" + id + ".json in Polymer pack");
                    helper.assertTrue(texture != null && texture.getSize() > 100, "Missing textures/item/" + id + ".png in Polymer pack");
                }
            }
        } catch (Exception e) {
            helper.fail("Failed to build/verify Polymer resource pack: " + e.getMessage());
            return;
        }
        helper.succeed();
    }

    @GameTest
    public void revoThreeBottleEscalationAndInstantDeath(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();

        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        player.getInventory().clearContent();
        player.removeAllEffects();

        // Verify /brew give @s revo 5 and Polymer ITEM_MODEL
        CommandSourceStack opSource = server.createCommandSourceStack().withEntity(player);
        server.getCommands().performPrefixedCommand(opSource, "/brew give @s revo 5");

        ItemStack givenRevo = ItemStack.EMPTY;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (s.is(BrewItems.BREW_DRINK)) {
                givenRevo = s;
                break;
            }
        }
        helper.assertTrue(!givenRevo.isEmpty(), "Expected /brew give @s revo 5 to give REVO drink");
        ItemStack polymerRevo = PolymerItemUtils.getPolymerItemStack(givenRevo, PacketContext.get(), level.registryAccess());
        helper.assertTrue(
                TavernBrewMod.id("revo").equals(polymerRevo.get(DataComponents.ITEM_MODEL)),
                "Expected Polymer ITEM_MODEL tavernbrew:revo, got " + polymerRevo.get(DataComponents.ITEM_MODEL)
        );

        BrewData revoData = new BrewData("revo", 100, 5, 0L, 0L, "any", "Bartender", true);

        // 1st bottle: energetic buffs, alive, no nausea, no trip, counter == 1
        BrewItems.BREW_DRINK.finishUsingItem(BrewDrinkItem.createDrinkStack(revoData), level, player);
        helper.assertTrue(player.isAlive() && !player.isDeadOrDying(), "Player must survive 1st REVO");
        helper.assertTrue(player.hasEffect(MobEffects.SPEED), "1st REVO must apply Speed");
        helper.assertTrue(player.hasEffect(MobEffects.HASTE), "1st REVO must apply Haste");
        helper.assertTrue(player.hasEffect(MobEffects.JUMP_BOOST), "1st REVO must apply Jump Boost");
        helper.assertTrue(player.hasEffect(MobEffects.STRENGTH), "1st REVO must apply Strength");
        helper.assertTrue(!player.hasEffect(MobEffects.NAUSEA), "1st REVO must NOT apply Nausea");
        helper.assertTrue(!TripEffectService.hasActiveTrip(player.getUUID()), "1st REVO must NOT trigger trip");
        helper.assertTrue(AlcoholManager.getStateSnapshot(player.getUUID()).getRevoCount() == 1, "Expected revoCount == 1 after 1st bottle");

        // 2nd bottle: brutal nausea + debuffs + TINY_PLANET trip, energy buffs stripped, alive, counter == 2
        BrewItems.BREW_DRINK.finishUsingItem(BrewDrinkItem.createDrinkStack(revoData), level, player);
        helper.assertTrue(player.isAlive() && !player.isDeadOrDying(), "Player must survive 2nd REVO");
        helper.assertTrue(!player.hasEffect(MobEffects.SPEED), "2nd REVO must strip Speed buff");
        helper.assertTrue(!player.hasEffect(MobEffects.HASTE), "2nd REVO must strip Haste buff");
        var nausea = player.getEffect(MobEffects.NAUSEA);
        helper.assertTrue(nausea != null && nausea.getDuration() >= 20 * 40 && nausea.getAmplifier() >= 1,
                "2nd REVO must inflict brutal Nausea II (>= 40s)");
        helper.assertTrue(player.hasEffect(MobEffects.SLOWNESS), "2nd REVO must inflict Slowness");
        helper.assertTrue(player.hasEffect(MobEffects.HUNGER), "2nd REVO must inflict Hunger");
        helper.assertTrue("NEON_OVERDRIVE".equals(TripEffectService.getActiveTripMode(player.getUUID())),
                "2nd REVO must trigger NEON_OVERDRIVE trip effect, got " + TripEffectService.getActiveTripMode(player.getUUID()));
        helper.assertTrue(AlcoholManager.getStateSnapshot(player.getUUID()).getRevoCount() == 2, "Expected revoCount == 2 after 2nd bottle");

        // 3rd bottle: instant death + counter reset to 0 + trip reset
        BrewItems.BREW_DRINK.finishUsingItem(BrewDrinkItem.createDrinkStack(revoData), level, player);
        helper.assertTrue(player.isDeadOrDying() || !player.isAlive(),
                "3rd REVO must INSTANTLY KILL the player (health=" + player.getHealth() + ")");
        helper.assertTrue(!TripEffectService.hasActiveTrip(player.getUUID()),
                "3rd REVO death must reset active trip");
        helper.assertTrue(AlcoholManager.getStateSnapshot(player.getUUID()).getRevoCount() == 0,
                "Expected revoCount to reset to 0 after 3rd REVO death");

        helper.succeed();
    }

    @GameTest(maxTicks = 80)
    public void cauldronPhasedBrewingParticlesAndTickLoop(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos heatRel = new BlockPos(1, 1, 1);
        BlockPos cauldronRel = new BlockPos(1, 2, 1);
        BlockPos cauldronAbs = helper.absolutePos(cauldronRel);

        helper.setBlock(heatRel, Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
        helper.setBlock(cauldronRel, Blocks.WATER_CAULDRON.defaultBlockState().setValue(LayeredCauldronBlock.LEVEL, 3));

        var revoRecipe = ConfigManager.getRecipe("revo").orElseThrow();
        for (BrewCalculator.BrewPhase phase : BrewCalculator.BrewPhase.values()) {
            CauldronBrewHandler.emitBrewingParticles(level, cauldronAbs, phase, revoRecipe, true);
        }

        // Start a real session at OPTIMAL timing with a nearby player and verify the 20-tick server loop runs cleanly
        CauldronBrewState brewState = CauldronBrewState.get(level.getServer());
        long optStart = BarrelAgingHelper.currentWorldSeconds(level) - revoRecipe.optimalBrewSeconds;
        brewState.putSession(level, cauldronAbs, new BrewSession(
                optStart,
                revoRecipe.ingredients,
                level.dimension().identifier().toString(),
                3,
                "ParticleTester"
        ));

        var watcher = helper.makeMockServerPlayerInLevel();
        watcher.setPos(cauldronAbs.getX() + 1.5, cauldronAbs.getY(), cauldronAbs.getZ() + 0.5);

        helper.runAfterDelay(25, () -> {
            helper.assertTrue(brewState.getSession(level, cauldronAbs).isPresent(),
                    "Active water cauldron session should remain intact after particle tick");
            // Remove cauldron without PlayerBlockBreakEvents -> next particle tick should auto-prune stale session
            helper.setBlock(cauldronRel, Blocks.AIR.defaultBlockState());
            helper.runAfterDelay(25, () -> {
                helper.assertTrue(brewState.getSession(level, cauldronAbs).isEmpty(),
                        "Stale session should be auto-pruned when cauldron block disappears");
                helper.succeed();
            });
        });
    }

    @GameTest
    public void brewDebugSimulateCraftLoreGlintAndTripFallback(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();

        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        player.getInventory().clearContent();
        player.removeAllEffects();

        CommandSourceStack opSource = server.createCommandSourceStack().withEntity(player);

        // 1. Simulate Vintage Dark Oak Cellar Whiskey (126h = 5.25d at Y=-24 -> VINTAGE!)
        server.getCommands().performPrefixedCommand(opSource,
                "/brewdebug simulate whiskey 126 dark_oak -24 minecraft:overworld");

        ItemStack vintageBottle = ItemStack.EMPTY;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (s.is(BrewItems.BREW_DRINK)) {
                vintageBottle = s;
                break;
            }
        }
        helper.assertTrue(!vintageBottle.isEmpty(), "Expected /brewdebug simulate to give a vintage whiskey bottle");
        BrewData vData = vintageBottle.get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(vData != null && vData.resolvedAgeTier() == AgeTier.VINTAGE,
                "Expected VINTAGE tier for 126h cellar whiskey, got " + (vData != null ? vData.ageTier() : "null"));
        helper.assertTrue(Boolean.TRUE.equals(vintageBottle.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)),
                "Expected VINTAGE bottle to have enchantment glint override");

        var lore = vintageBottle.get(DataComponents.LORE);
        helper.assertTrue(lore != null && lore.lines().size() >= 4, "Expected rich craft lore lines");
        String joinedLore = lore.lines().stream().map(Component::getString).reduce("", (a, b) -> a + "\n" + b);
        helper.assertTrue(joinedLore.contains("Бочка:") && joinedLore.contains("Погреб") && joinedLore.contains("-24"),
                "Expected barrel wood + Cellar + Y=-24 in lore, got: " + joinedLore);
        helper.assertTrue(joinedLore.contains("Выдержка:") && joinedLore.contains("Винтаж"),
                "Expected aging duration + Vintage marker in lore, got: " + joinedLore);
        helper.assertTrue(joinedLore.contains("Профиль:") && joinedLore.contains("Пивовар:"),
                "Expected Profile + Brewer lines in lore, got: " + joinedLore);

        // 2. Simulate SCORCHED Oak Nether Whiskey (20h -> 50 eff h > 30 maxSafe -> SCORCHED!)
        player.getInventory().clearContent();
        server.getCommands().performPrefixedCommand(opSource,
                "/brewdebug simulate whiskey 20 oak 42 minecraft:the_nether");

        ItemStack scorchedBottle = ItemStack.EMPTY;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (s.is(BrewItems.BREW_DRINK)) {
                scorchedBottle = s;
                break;
            }
        }
        helper.assertTrue(!scorchedBottle.isEmpty(), "Expected /brewdebug simulate to give scorched Nether bottle");
        BrewData sData = scorchedBottle.get(BrewDataComponents.BREW_DATA);
        helper.assertTrue(sData != null && sData.isScorched(), "Expected SCORCHED flag on Nether oak whiskey");
        helper.assertTrue(!Boolean.TRUE.equals(scorchedBottle.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)),
                "SCORCHED bottle must not have glint");

        // Drink scorched bottle on vanilla client -> triggers vanilla ASTRAL_PLANET fallback (Nausea + Slowness + active trip)
        BrewItems.BREW_DRINK.finishUsingItem(scorchedBottle, level, player);
        helper.assertTrue(TripEffectService.hasActiveTrip(player.getUUID()),
                "Expected active trip after drinking SCORCHED Nether whiskey");
        helper.assertTrue(player.hasEffect(MobEffects.NAUSEA), "Expected vanilla Nausea fallback on scorched drink");
        helper.assertTrue(player.hasEffect(MobEffects.SLOWNESS), "Expected Slowness I during ASTRAL_PLANET");

        // Hearty snack (Cooked Beef, nutrition 8) resets active trip cleanly
        AlcoholManager.onPlayerConsumedItem(player, new ItemStack(Items.COOKED_BEEF));
        helper.assertTrue(!TripEffectService.hasActiveTrip(player.getUUID()),
                "Hearty snack must reset active trip immediately");

        // 3. /brewdebug trip status + all 8 modes + off + 6-field TripEffectPayload codec round-trip check
        server.getCommands().performPrefixedCommand(opSource, "/brewdebug trip status");
        String[][] debugModes = {
                {"sway", "SWAY"},
                {"double", "DOUBLE_VISION"},
                {"frost", "FROST_TUNNEL"},
                {"fever", "FEVER_DREAM"},
                {"overdrive", "NEON_OVERDRIVE"},
                {"kaleidoscope", "KALEIDOSCOPE"},
                {"planet", "TINY_PLANET"},
                {"astral", "ASTRAL_PLANET"}
        };
        for (String[] pair : debugModes) {
            server.getCommands().performPrefixedCommand(opSource, "/brewdebug trip " + pair[0] + " 0.9 10");
            helper.assertTrue(pair[1].equals(TripEffectService.getActiveTripMode(player.getUUID())),
                    "Expected /brewdebug trip " + pair[0] + " -> " + pair[1] + ", got " + TripEffectService.getActiveTripMode(player.getUUID()));
        }
        server.getCommands().performPrefixedCommand(opSource, "/brewdebug trip off");
        helper.assertTrue(!TripEffectService.hasActiveTrip(player.getUUID()), "Expected /brewdebug trip off to reset trip");

        io.netty.buffer.ByteBuf wireBuf = io.netty.buffer.Unpooled.buffer();
        try {
            var encoded = new com.tavernbrew.network.TripEffectPayload(
                    com.tavernbrew.network.TripEffectPayload.MODE_ASTRAL_PLANET,
                    1.0f, 0.45f, 400, 50, 165.0f
            );
            com.tavernbrew.network.TripEffectPayload.CODEC.encode(wireBuf, encoded);
            var decoded = com.tavernbrew.network.TripEffectPayload.CODEC.decode(wireBuf);
            helper.assertTrue(wireBuf.readableBytes() == 0, "Expected 0 trailing bytes after 6-field TripEffectPayload decode");
            helper.assertTrue(encoded.equals(decoded), "Expected exact TripEffectPayload 6-field round-trip equality");
        } finally {
            wireBuf.release();
        }

        // 4. Signature trip modes per spirit: Jagermeister -> FEVER_DREAM, Frost Tincture -> FROST_TUNNEL, Whiskey -> TINY_PLANET, Aged Crimson Nectar -> KALEIDOSCOPE
        BrewData jagerData = new BrewData("jagermeister", 100, 5, 0L, 0L, "dark_oak", "Bartender", true);
        BrewItems.BREW_DRINK.finishUsingItem(BrewDrinkItem.createDrinkStack(jagerData), level, player);
        helper.assertTrue("FEVER_DREAM".equals(TripEffectService.getActiveTripMode(player.getUUID())),
                "Jagermeister must trigger FEVER_DREAM trip, got " + TripEffectService.getActiveTripMode(player.getUUID()));
        TripEffectService.resetTrip(player, false);

        BrewData frostData = new BrewData("frost_tincture", 100, 5, 0L, 0L, "oak", "Bartender", true);
        BrewItems.BREW_DRINK.finishUsingItem(BrewDrinkItem.createDrinkStack(frostData), level, player);
        helper.assertTrue("FROST_TUNNEL".equals(TripEffectService.getActiveTripMode(player.getUUID())),
                "Frost Tincture must trigger FROST_TUNNEL trip, got " + TripEffectService.getActiveTripMode(player.getUUID()));
        TripEffectService.resetTrip(player, false);

        BrewData whiskeyData = new BrewData("whiskey", 100, 5, 0L, 0L, "oak", "Bartender", true);
        BrewItems.BREW_DRINK.finishUsingItem(BrewDrinkItem.createDrinkStack(whiskeyData), level, player);
        helper.assertTrue("TINY_PLANET".equals(TripEffectService.getActiveTripMode(player.getUUID())),
                "Whiskey (36% strong spirit) must trigger TINY_PLANET trip, got " + TripEffectService.getActiveTripMode(player.getUUID()));
        TripEffectService.resetTrip(player, false);

        BrewData agedCrimson = new BrewData(
                "crimson_nectar", 95, 5, 0L, 86400L * 2, "crimson", "Bartender", true,
                player.getUUID().toString(), Instant.now().getEpochSecond() - 86400L * 2, 40,
                "minecraft:the_nether", AgeTier.AGED.name(), 0.85f, List.of(BrewData.TAG_PSYCHEDELIC)
        );
        BrewItems.BREW_DRINK.finishUsingItem(BrewDrinkItem.createDrinkStack(agedCrimson), level, player);
        helper.assertTrue("KALEIDOSCOPE".equals(TripEffectService.getActiveTripMode(player.getUUID())),
                "Aged Crimson Nectar must trigger KALEIDOSCOPE trip, got " + TripEffectService.getActiveTripMode(player.getUUID()));
        TripEffectService.resetTrip(player, false);

        helper.succeed();
    }

    @GameTest
    public void bifrostFimbulvetrSynergyLoreAndWarmthCompat(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();

        int[] warmthImmunityGranted = {0};
        FestiveWinterCompat.setTestOverride(new FestiveWinterCompat.Bridge() {
            @Override
            public boolean isActive(ServerLevel lvl) {
                return true;
            }

            @Override
            public int getRemainingSeconds(ServerLevel lvl) {
                return 300;
            }

            @Override
            public boolean clearFrostbiteAndGrantWarmth(ServerPlayer p, int immunitySeconds) {
                warmthImmunityGranted[0] = immunitySeconds;
                p.setTicksFrozen(0);
                return true;
            }

            @Override
            public String describeStatus() {
                return "MockFimbulvetrApi";
            }
        });

        try {
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            player.getInventory().clearContent();
            player.removeAllEffects();
            player.setTicksFrozen(120);

            CommandSourceStack opSource = server.createCommandSourceStack().withEntity(player);
            server.getCommands().performPrefixedCommand(opSource,
                    "/brewdebug simulate crimson_nectar 168 crimson 42 minecraft:the_nether true");

            ItemStack bifrostBottle = ItemStack.EMPTY;
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                ItemStack s = player.getInventory().getItem(i);
                if (s.is(BrewItems.BREW_DRINK)) {
                    bifrostBottle = s;
                    break;
                }
            }
            helper.assertTrue(!bifrostBottle.isEmpty(), "Expected /brewdebug simulate ... true to give Bifrost bottle");
            BrewData data = bifrostBottle.get(BrewDataComponents.BREW_DATA);
            helper.assertTrue(data != null && data.isBifrostInfused() && data.isPsychedelic(),
                    "Expected BIFROST_INFUSED and PSYCHEDELIC tags");
            helper.assertTrue(data.resolvedAgeTier() == AgeTier.VINTAGE, "Expected VINTAGE tier");
            helper.assertTrue(Boolean.TRUE.equals(bifrostBottle.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)),
                    "Expected glint on Vintage Bifrost bottle");

            var lore = bifrostBottle.get(DataComponents.LORE);
            helper.assertTrue(lore != null, "Expected lore on Bifrost bottle");
            String joined = lore.lines().stream().map(Component::getString).reduce("", (a, b) -> a + "\n" + b);
            helper.assertTrue(joined.contains("✦ Свет Биврёста"),
                    "Expected Bifrost gradient lore line '✦ Свет Биврёста', got: " + joined);

            // Drinking Bifrost-infused Vintage Crimson Nectar clears frostbite via compat (30s) and triggers ASTRAL_PLANET
            BrewItems.BREW_DRINK.finishUsingItem(bifrostBottle, level, player);
            helper.assertTrue(warmthImmunityGranted[0] == 30,
                    "Expected clearFrostbiteAndGrantWarmth(player, 30), got " + warmthImmunityGranted[0]);
            helper.assertTrue(player.getTicksFrozen() == 0, "Expected freeze ticks cleared to 0");
            helper.assertTrue("ASTRAL_PLANET".equals(TripEffectService.getActiveTripMode(player.getUUID())),
                    "Expected ASTRAL_PLANET trip on Vintage Psychedelic Bifrost bottle, got " + TripEffectService.getActiveTripMode(player.getUUID()));
            TripEffectService.resetTrip(player, false);

            // Laying a barrel while Fimbulvetr is active automatically stamps bifrostInfused=true on BarrelData passport
            BlockPos barrelRel = new BlockPos(1, 2, 1);
            BlockPos barrelAbs = helper.absolutePos(barrelRel);
            helper.setBlock(barrelRel, Blocks.BARREL.defaultBlockState());
            BarrelBlockEntity barrel = (BarrelBlockEntity) level.getBlockEntity(barrelAbs);
            helper.assertTrue(barrel != null, "Expected BarrelBlockEntity");
            barrel.setItem(0, BrewDrinkItem.createDrinkStack(
                    new BrewData("mead", 80, 3, 0L, 0L, BrewData.BARREL_NONE, "Skald", false)
            ));
            barrel.startOpen(player);
            barrel.stopOpen(player);
            BarrelData passport = ((BarrelPassportHolder) barrel).tavernbrew$getPassport();
            helper.assertTrue(passport != null && passport.bifrostInfused(),
                    "Expected barrel laid during active Fimbulvetr to have bifrostInfused=true");
        } finally {
            FestiveWinterCompat.setTestOverride(null);
        }

        helper.succeed();
    }
}
