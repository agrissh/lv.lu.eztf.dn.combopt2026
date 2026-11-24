package lv.lu.eztf.dn.combopt.matchmaking;

import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.SolverConfig;
import lv.lu.eztf.dn.combopt.matchmaking.domain.Game;
import lv.lu.eztf.dn.combopt.matchmaking.domain.Player;
import lv.lu.eztf.dn.combopt.matchmaking.domain.Team;
import lv.lu.eztf.dn.combopt.matchmaking.simulation.FifoPolicy;
import lv.lu.eztf.dn.combopt.matchmaking.simulation.MatchmakingPolicy;
import lv.lu.eztf.dn.combopt.matchmaking.simulation.SimulationEngine;
import lv.lu.eztf.dn.combopt.matchmaking.simulation.TimefoldPolicy;
import lv.lu.eztf.dn.combopt.matchmaking.solver.CostFunction;

import java.time.Duration;

public class Simulation {
    public static void main(String[] args) {
        /*MatchmakingPolicy policy = new FifoPolicy();
        SimulationEngine engine = new SimulationEngine(policy, 5, 120, 0.1, 42);
        engine.simulate(3600, 2);
        engine.printStats();*/

        var solverFactory = SolverFactory.<Game>create(
                new SolverConfig()
                        .withSolutionClass(Game.class)
                        .withEntityClasses(Player.class, Team.class)
                        .withConstraintProviderClass(CostFunction.class)
                        .withTerminationSpentLimit(Duration.ofMillis(1000))
        );

        var engine = new SimulationEngine(
                new TimefoldPolicy(solverFactory),
                    5, 120, 0.1, 42
        );

        engine.simulate(3600, 2);
        engine.printStats();
    }
}
