/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.beam.sdk.jmh.transforms;

import java.util.concurrent.TimeUnit;
import org.apache.beam.sdk.state.TimeDomain;
import org.apache.beam.sdk.state.TimerSpec;
import org.apache.beam.sdk.state.TimerSpecs;
import org.apache.beam.sdk.transforms.DoFn;
import org.apache.beam.sdk.transforms.reflect.DoFnInvoker;
import org.apache.beam.sdk.transforms.reflect.DoFnInvokers;
import org.apache.beam.sdk.transforms.reflect.DoFnSignature.TimerDeclaration;
import org.apache.beam.sdk.transforms.reflect.DoFnSignature.TimerFamilyDeclaration;
import org.apache.beam.sdk.transforms.windowing.BoundedWindow;
import org.apache.beam.sdk.transforms.windowing.GlobalWindow;
import org.apache.beam.sdk.values.OutputBuilder;
import org.joda.time.Instant;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Benchmarks for {@link DoFnInvoker} instantiation and method dispatch ({@code @ProcessElement},
 * {@code @OnTimer}, and {@code @OnTimerFamily}).
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class DoFnInvokerBenchmark {

  /** Sample DoFn with extra-parameter ProcessElement, static timers, and a timer family. */
  public static class TimerDoFn extends DoFn<String, String> {
    @TimerId("t1")
    @SuppressWarnings("unused")
    private final TimerSpec t1 = TimerSpecs.timer(TimeDomain.EVENT_TIME);

    @TimerId("t2")
    @SuppressWarnings("unused")
    private final TimerSpec t2 = TimerSpecs.timer(TimeDomain.PROCESSING_TIME);

    @TimerFamily("fam1")
    @SuppressWarnings("unused")
    private final TimerSpec fam1 = TimerSpecs.timerMap(TimeDomain.EVENT_TIME);

    long counter;

    @ProcessElement
    public void processElement(
        @Element String element,
        @Timestamp Instant ts,
        BoundedWindow window,
        OutputReceiver<String> out) {
      counter += element.length() + ts.getMillis();
      out.output(element);
    }

    @OnTimer("t1")
    public void onTimer1(@Timestamp Instant ts, BoundedWindow window) {
      counter += ts.getMillis();
    }

    @OnTimer("t2")
    public void onTimer2(@Timestamp Instant ts, BoundedWindow window) {
      counter += ts.getMillis() + 1;
    }

    @OnTimerFamily("fam1")
    public void onTimerFamily(@TimerId String timerId, @Timestamp Instant ts) {
      counter += timerId.length() + ts.getMillis();
    }
  }

  @State(Scope.Benchmark)
  public static class BenchmarkState {
    TimerDoFn fn;
    DoFnInvoker<String, String> invoker;
    DoFnInvoker.ArgumentProvider<String, String> args;
    String lastOutput;

    @Setup
    public void setUp() {
      fn = new TimerDoFn();
      invoker = DoFnInvokers.invokerFor(fn);
      Instant now = Instant.ofEpochMilli(1_700_000_000_000L);
      DoFn.OutputReceiver<String> receiver =
          new DoFn.OutputReceiver<String>() {
            @Override
            public void output(String output) {
              lastOutput = output;
            }

            @Override
            public void outputWithTimestamp(String output, Instant timestamp) {
              lastOutput = output;
            }

            @Override
            public OutputBuilder<String> builder(String value) {
              throw new UnsupportedOperationException();
            }
          };
      args =
          new DoFnInvoker.BaseArgumentProvider<String, String>() {
            @Override
            public String element(DoFn<String, String> doFn) {
              return "hello-beam";
            }

            @Override
            public Instant timestamp(DoFn<String, String> doFn) {
              return now;
            }

            @Override
            public BoundedWindow window() {
              return GlobalWindow.INSTANCE;
            }

            @Override
            public DoFn.OutputReceiver<String> outputReceiver(DoFn<String, String> doFn) {
              return receiver;
            }

            @Override
            public String timerId(DoFn<String, String> doFn) {
              return "dyn-key";
            }

            @Override
            public String getErrorContext() {
              return "DoFnInvokerBenchmark";
            }
          };
    }
  }

  @Benchmark
  public DoFnInvoker<String, String> invokerForTimerDoFn(BenchmarkState state) {
    return DoFnInvokers.invokerFor(state.fn);
  }

  @Benchmark
  public long invokeProcessElement(BenchmarkState state) {
    state.invoker.invokeProcessElement(state.args);
    return state.fn.counter;
  }

  private static final String TIMER_2_ID = TimerDeclaration.PREFIX + "t2";
  private static final String TIMER_FAMILY_1_ID = TimerFamilyDeclaration.PREFIX + "fam1";

  @Benchmark
  public long invokeOnTimer(BenchmarkState state) {
    state.invoker.invokeOnTimer(TIMER_2_ID, "", state.args);
    return state.fn.counter;
  }

  @Benchmark
  public long invokeOnTimerFamily(BenchmarkState state) {
    state.invoker.invokeOnTimer("dyn-key", TIMER_FAMILY_1_ID, state.args);
    return state.fn.counter;
  }
}
