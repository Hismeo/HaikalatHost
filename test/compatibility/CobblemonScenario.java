package com.haikalat.check.compat;

import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.battles.*;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import net.minecraft.server.level.ServerPlayer;
import java.util.*;

final class CobblemonScenario {
    private static PokemonBattle battle;
    private static final List<PokemonEntity> spawned = new ArrayList<>();
    private static volatile int maxTurn, choices, minHealth, initialHealth;
    private static volatile String battleId="";
    private static Pokemon partner;
    private static PokemonEntity pendingWild;
    private static ShowdownActionRequest pendingRequest;
    private static int requestSeenTick;

    static void reset(ServerPlayer p) {
        var previous=BattleRegistry.getBattleByParticipatingPlayer(p);
        if(previous!=null) previous.stop();
        battle=null; spawned.clear(); partner=null; pendingWild=null; pendingRequest=null; requestSeenTick=0;
        maxTurn=0; choices=0; minHealth=0; initialHealth=0; battleId="";
    }

    private static PokemonEntity spawn(ServerPlayer p,String properties,double x,double z) {
        var entity=PokemonProperties.Companion.parse(properties).createEntity(p.level(),p);
        entity.moveTo(x,200,z,180,0);
        entity.addTag("compat_fixture");
        p.serverLevel().addFreshEntity(entity);
        spawned.add(entity);
        CompatProbe.record("Pokemon " + properties + " " + entity.getUUID());
        return entity;
    }

    static void models(ServerPlayer p) {
        spawn(p,"rayquaza level=100 alpha=true",-8,8);
        spawn(p,"charizard level=100 shiny=true",0,5);
        spawn(p,"garchomp level=100 alpha=true",8,8);
    }

    static void battle(ServerPlayer p) {
        var party=Cobblemon.INSTANCE.getStorage().getParty(p);
        party.clearParty();
        partner=PokemonProperties.Companion.parse("snorlax level=100 moves=tackle,rest,crunch,body_slam").create(p);
        partner.getMoveSet().clear();
        for(String move:List.of("tackle","crunch","rest","bodyslam"))
            partner.getMoveSet().add(com.cobblemon.mod.common.api.moves.Moves.getByName(move).create());
        party.set(0,partner);
        party.heal();
        var wild=spawn(p,"garchomp level=100 alpha=true moves=tackle,dragon_claw,crunch,dig",0,7);
        wild.getPokemon().getMoveSet().clear();
        for(String move:List.of("dragonclaw","tackle","crunch","dig"))
            wild.getPokemon().getMoveSet().add(com.cobblemon.mod.common.api.moves.Moves.getByName(move).create());
        initialHealth=wild.getPokemon().getCurrentHealth(); minHealth=initialHealth;
        pendingWild=wild;
    }

    private static void startBattle(ServerPlayer p) {
        var wild=pendingWild;pendingWild=null;
        CompatProbe.record("Wild spawn settled ticks="+wild.tickCount+" pokemonState="+wild.getPokemon().getState());
        var result=BattleBuilder.INSTANCE.pve(p,wild);
        CompatProbe.require(result instanceof SuccessfulBattleStart,"Battle start failed " + result);
        battle=((SuccessfulBattleStart)result).getBattle();
        battle.setMute(false);
        battleId=battle.getBattleId().toString();
        CompatProbe.record("Started real PvE battle " + battleId);
    }

    static void tick(ServerPlayer p,int tick) {
        if (pendingWild!=null && tick>=30) startBattle(p);
        if (battle==null) return;
        maxTurn=Math.max(maxTurn,battle.getTurn());
        if(!spawned.isEmpty()) minHealth=Math.min(minHealth,spawned.getFirst().getPokemon().getCurrentHealth());
        var actor=battle.getActor(p);
        var request=actor.getRequest();
        if(!actor.getMustChoose() || request==null || request.getWait() || request.getActive()==null) return;
        if (pendingRequest != request) { pendingRequest=request; requestSeenTick=tick; }
        if (tick-requestSeenTick < 20 || !battle.getDispatches().isEmpty()) return;
        var responses=new ArrayList<ShowdownActionResponse>();
        for(int slot=0; slot<request.getActive().size(); slot++) {
            var moveset=request.getActive().get(slot);
            var move=moveset.getMoves().stream().filter(InBattleMove::canBeUsed).findFirst().orElseThrow();
            var targets=move.getTargets(actor.getActivePokemon().get(slot));
            String target=targets==null || targets.isEmpty() ? null : targets.getFirst().getPNX();
            responses.add(new MoveActionResponse(move.getId(),target,null));
        }
        if(responses.isEmpty()) return;
        actor.setActionResponses(responses);
        choices++;
        CompatProbe.record("Battle turn " + battle.getTurn() + " " + responses);
    }

    static Map<String,Object> evidence(ServerPlayer p) {
        var data=new LinkedHashMap<String,Object>();
        data.put("battleId",battleId); data.put("maxTurn",maxTurn);data.put("submittedChoices",choices);
        data.put("initialOpponentHealth",initialHealth); data.put("minOpponentHealth",minHealth);
        if(p!=null && battle!=null) {
            var actors=new ArrayList<Map<String,Object>>();
            for(var actor:battle.getActors()) actors.add(Map.of("type",actor.getClass().getSimpleName(),"id",actor.getShowdownId(),"mustChoose",actor.getMustChoose(),"responses",actor.getResponses().toString(),"request",String.valueOf(actor.getRequest()),"sendingOut",actor.getStillSendingOutCount()));
            data.put("actors",actors);data.put("dispatches",battle.getDispatches().size());data.put("dispatchResult",String.valueOf(battle.getDispatchResult()));data.put("ended",battle.getEnded());data.put("battleLog",new ArrayList<>(battle.getBattleLog()));
        }
        if(p!=null) {
            var pokemon=new ArrayList<Map<String,Object>>();
            for(var e:spawned) pokemon.add(Map.of("uuid",e.getUUID().toString(),"species",e.getPokemon().getSpecies().getName(),
                    "level",e.getPokemon().getLevel(),"alpha",e.getPokemon().isAlpha(),"health",e.getPokemon().getCurrentHealth()));
            data.put("pokemon",pokemon);
        }
        return data;
    }

    static void verifyModels() { CompatProbe.require(spawned.size()==3,"Pokemon models not spawned"); }
    static void verifyBattle() {
        CompatProbe.require(!battleId.isEmpty(),"No battle");
        CompatProbe.require(maxTurn>=3 && choices>=2,"Battle did not progress " + maxTurn + " / " + choices);
        CompatProbe.require(minHealth<initialHealth,"Battle caused no health change");
    }
}
