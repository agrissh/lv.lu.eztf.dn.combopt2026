package lv.lu.eztf.dn.combopt.matchmaking.simulation;

import lv.lu.eztf.dn.combopt.matchmaking.domain.Game;

@FunctionalInterface
public interface MatchmakingPolicy {
    Game match(Game problem);
}
