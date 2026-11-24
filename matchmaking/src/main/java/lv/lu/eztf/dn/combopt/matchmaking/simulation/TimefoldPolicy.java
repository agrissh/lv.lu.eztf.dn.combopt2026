package lv.lu.eztf.dn.combopt.matchmaking.simulation;

import ai.timefold.solver.core.api.solver.SolverFactory;
import lv.lu.eztf.dn.combopt.matchmaking.domain.Game;

public class TimefoldPolicy implements MatchmakingPolicy {

    private final SolverFactory<Game> solverFactory;

    public TimefoldPolicy(SolverFactory<Game> solverFactory) {
        this.solverFactory = solverFactory;
    }

    @Override
    public Game match(Game game) {
        return solverFactory.buildSolver().solve(game);
    }
}