package de.dhbw.rahmlab.casadi;

import de.dhbw.rahmlab.casadi.api.core.wrapper.CoreWrapper;
import de.dhbw.rahmlab.casadi.impl.casadi.CodeGenerator;
import de.dhbw.rahmlab.casadi.impl.casadi.DM;
import de.dhbw.rahmlab.casadi.impl.casadi.Function;
import de.dhbw.rahmlab.casadi.impl.casadi.GenericType;
import de.dhbw.rahmlab.casadi.impl.casadi.Importer;
import de.dhbw.rahmlab.casadi.impl.casadi.MX;
import de.dhbw.rahmlab.casadi.impl.casadi.SX;
import de.dhbw.rahmlab.casadi.impl.std.Dict;
import de.dhbw.rahmlab.casadi.impl.std.StdVectorDM;
import de.dhbw.rahmlab.casadi.impl.std.StdVectorMX;
import de.dhbw.rahmlab.casadi.impl.std.StdVectorSX;
import de.dhbw.rahmlab.casadi.implUtil.WrapUtil;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Micro-benchmarks for the C code generation and JIT compilation paths of
 * {@code Demo8CodeGenerationSolution}.
 *
 * Build: mvn -Pbenchmark package
 *
 * Run: java -jar target/JCasADi-1.0-SNAPSHOT-benchmarks.jar
 */
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3)
@Measurement(iterations = 10)
@Fork(1)
public class CodeGenerationBenchmark {

    /**
     * Number of nested transcendental operations of the computationally heavy
     * function. Tune this to scale the per-call computation time.
     */
    private static final int HEAVY_ITERATIONS = 2000;

    /**
     * Creates a smooth function that is expensive to evaluate, used both for the
     * pure call baseline and - via the generated C code - for the external load
     * and JIT compile benchmarks. The single-use recurrence keeps the expression
     * size linear ({@code O(n)}) while each call performs {@code n} sin
     * evaluations, so the computation dominates the wrapper overhead.
     */
    private static Function createComputationallyHeavyFunction(String name) {
        SX x = SxStatic.sym("x");
        SX acc = x;
        for (int i = 0; i < HEAVY_ITERATIONS; i++) {
            acc = SxStatic.plus(SxStatic.sin(acc), x);
        }
        return new Function(name, new StdVectorSX(new SX[] { x }),
                new StdVectorSX(new SX[] { acc }));
    }

    @State(Scope.Benchmark)
    public static class BenchmarkState {

        Function fSx;
        Function fMx;
        Function f1;
        Function g1;
        Function fHeavy;
        Dict optionsWithHeader;
        Dict jitOptionsO3;
        StdVectorDM arg;

        @Setup(Level.Trial)
        public void setup() throws Exception {
            SX x = SxStatic.sym("x", 2);
            SX y = SxStatic.sym("y");
            fSx = new Function("f", new StdVectorSX(new SX[] { x, y }),
                    new StdVectorSX(new SX[] { SxStatic.minus(SxStatic.sqrt(x), y) }));

            MX xx = MxStatic.sym("x", 2);
            MX yy = MxStatic.sym("y");
            fMx = new Function("f", new StdVectorMX(new MX[] { xx, yy }),
                    new StdVectorMX(new MX[] { MxStatic.minus(MxStatic.sqrt(xx), yy) }));

            SX x1 = SxStatic.sym("x");
            SX y1 = SxStatic.sym("y");
            f1 = new Function("f", new StdVectorSX(new SX[] { x1 }),
                    new StdVectorSX(new SX[] { SxStatic.sin(x1) }));
            g1 = new Function("g", new StdVectorSX(new SX[] { y1 }),
                    new StdVectorSX(new SX[] { SxStatic.cos(y1) }));
            // The computationally heavy function, called directly as the unloaded
            // baseline and generated into gen.c/gen.so as "f" below.
            fHeavy = createComputationallyHeavyFunction("f");

            optionsWithHeader = new Dict();
            optionsWithHeader.put("with_header", new GenericType(true));

            jitOptionsO3 = new Dict();
            jitOptionsO3.put("flags", new GenericType("-O3"));

            // Pre-generate gen.c and compile gen.so so that neither C code
            // generation nor gcc time ends up in the JIT/load measurements.
            CodeGenerator codeGenerator = new CodeGenerator("gen.c", optionsWithHeader);
            codeGenerator.add(fHeavy);
            codeGenerator.add(g1);
            codeGenerator.generate();
            compileToSharedLibrary("gen.c", "gen.so");

            arg = new StdVectorDM(new DM[] { new DM(3.14) });
        }

        @TearDown(Level.Iteration)
        public void tearDown() {
            System.gc();
            WrapUtil.MANUAL_CLEANER.cleanupUnreachable();
        }

        private static void compileToSharedLibrary(String cFile, String soFile) throws Exception {
            ProcessBuilder pb = new ProcessBuilder("gcc", "-shared", "-fPIC", "-o", soFile, cFile);
            pb.redirectErrorStream(true);
            Process process = pb.start();
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                throw new IllegalStateException("gcc failed with exit code " + exitCode + " for " + cFile);
            }
        }
    }

    @Benchmark
    public Function generateSxDefault(BenchmarkState state) {
        state.fSx.generate("fun");
        return state.fSx;
    }

    @Benchmark
    public Function generateSxWithHeader(BenchmarkState state) {
        state.fSx.generate("fun2", state.optionsWithHeader);
        return state.fSx;
    }

    @Benchmark
    public Function generateMxWithHeader(BenchmarkState state) {
        state.fMx.generate("fun3", state.optionsWithHeader);
        return state.fMx;
    }

    @Benchmark
    public CodeGenerator generateCodeGenerator(BenchmarkState state) {
        CodeGenerator codeGenerator = new CodeGenerator("gen_bm.c", state.optionsWithHeader);
        codeGenerator.add(state.f1);
        codeGenerator.add(state.g1);
        codeGenerator.generate();
        return codeGenerator;
    }

    @Benchmark
    public StdVectorDM pureFunctionCall(BenchmarkState state) {
        StdVectorDM res = new StdVectorDM();
        state.fHeavy.call(state.arg, res);
        return res;
    }

    @Benchmark
    public StdVectorDM externalLoadAndCall(BenchmarkState state) {
        Function fLoaded = CoreWrapper.external("f", "./gen.so").getCasADiObject();
        StdVectorDM res = new StdVectorDM();
        fLoaded.call(state.arg, res);
        return res;
    }

    @Benchmark
    public StdVectorDM jitCompileAndCall(BenchmarkState state) {
        Importer cImporter = new Importer("gen.c", "shell");
        Function fJIT = CoreWrapper.external("f", cImporter).getCasADiObject();
        StdVectorDM res = new StdVectorDM();
        fJIT.call(state.arg, res);
        return res;
    }

    @Benchmark
    public StdVectorDM jitCompileO3AndCall(BenchmarkState state) {
        Importer cImporter = new Importer("gen.c", "shell", state.jitOptionsO3);
        Function fJIT = CoreWrapper.external("f", cImporter).getCasADiObject();
        StdVectorDM res = new StdVectorDM();
        fJIT.call(state.arg, res);
        return res;
    }
}
