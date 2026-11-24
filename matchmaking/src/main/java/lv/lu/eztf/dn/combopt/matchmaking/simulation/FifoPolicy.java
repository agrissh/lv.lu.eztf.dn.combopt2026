package lv.lu.eztf.dn.combopt.matchmaking.simulation;

import lv.lu.eztf.dn.combopt.matchmaking.domain.*;

import java.util.List;

public class FifoPolicy implements MatchmakingPolicy {

    @Override
    public Game match(Game game) {
        List<Player> players = game.getPlayerList();
        int index = 0;

        for (Team team : game.getTeamList()) {
            if (index + team.getNrOfPlayers() > players.size()) {
                break;
            }

            for (int i = 0; i < team.getNrOfPlayers(); i++) {
                players.get(index++).setAssignedTeam(team);
            }
        }

        return game;
    }
}