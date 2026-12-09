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
package org.apache.beam.fn.harness.jmh;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.beam.fn.harness.Cache;
import org.apache.beam.fn.harness.Caches;
import org.apache.beam.fn.harness.state.BeamFnStateClient;
import org.apache.beam.fn.harness.state.FnApiStateAccessor;
import org.apache.beam.fn.harness.state.FnApiTimerBundleTracker;
import org.apache.beam.model.fnexecution.v1.BeamFnApi.ProcessBundleRequest.CacheToken;
import org.apache.beam.model.fnexecution.v1.BeamFnApi.StateRequest;
import org.apache.beam.model.fnexecution.v1.BeamFnApi.StateResponse;
import org.apache.beam.sdk.coders.Coder;
import org.apache.beam.sdk.coders.StringUtf8Coder;
import org.apache.beam.sdk.options.PipelineOptionsFactory;
import org.apache.beam.sdk.state.BagState;
import org.apache.beam.sdk.state.MapState;
import org.apache.beam.sdk.state.StateSpec;
import org.apache.beam.sdk.state.StateSpecs;
import org.apache.beam.sdk.state.TimeDomain;
import org.apache.beam.sdk.state.ValueState;
import org.apache.beam.sdk.transforms.windowing.BoundedWindow;
import org.apache.beam.sdk.transforms.windowing.GlobalWindow;
import org.apache.beam.sdk.transforms.windowing.PaneInfo;
import org.apache.beam.sdk.util.construction.Timer;
import org.apache.beam.sdk.values.CausedByDrain;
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
 * Benchmarks for {@link FnApiStateAccessor} bundle-local user state lookup and {@link
 * FnApiTimerBundleTracker} timer tracking.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class FnApiStateAndTimerBenchmark {

  @State(Scope.Benchmark)
  public static class BenchmarkState {
    FnApiStateAccessor<String> accessor;
    StateSpec<ValueState<String>> valueSpec;
    StateSpec<BagState<String>> bagSpec;
    StateSpec<MapState<String, String>> mapSpec;

    FnApiTimerBundleTracker<String> timerTracker;
    AtomicReference<String> currentTimerKey;
    String[] timerKeys;
    Timer<String>[] timers;

    @Setup
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void setUp() {
      BeamFnStateClient noopClient =
          (StateRequest.Builder requestBuilder) ->
              CompletableFuture.completedFuture(StateResponse.getDefaultInstance());
      Cache<Object, Object> bundleCache = Caches.eternal();
      Cache<Object, Object> processWideCache = Caches.eternal();
      List<CacheToken> cacheTokens = Collections.emptyList();

      FnApiStateAccessor.Factory<String> factory =
          new FnApiStateAccessor.Factory<>(
              PipelineOptionsFactory.create(),
              Collections.emptySet(),
              "ptransform-1",
              () -> "bundle-1",
              () -> cacheTokens,
              () -> bundleCache,
              processWideCache,
              Collections.emptyMap(),
              noopClient,
              StringUtf8Coder.of(),
              (Coder<BoundedWindow>) (Coder) GlobalWindow.Coder.INSTANCE);
      accessor = factory.create();
      accessor.setKeyAndWindowContext(
          new FnApiStateAccessor.MutatingStateContext<String, BoundedWindow>() {
            @Override
            public String getCurrentKey() {
              return "hot-key";
            }

            @Override
            public BoundedWindow getCurrentWindow() {
              return GlobalWindow.INSTANCE;
            }
          });

      valueSpec = StateSpecs.value(StringUtf8Coder.of());
      bagSpec = StateSpecs.bag(StringUtf8Coder.of());
      mapSpec = StateSpecs.map(StringUtf8Coder.of(), StringUtf8Coder.of());

      // Warm bundle-local state object cache.
      accessor.bindValue("v1", valueSpec, StringUtf8Coder.of());
      accessor.bindBag("b1", bagSpec, StringUtf8Coder.of());
      accessor.bindMap("m1", mapSpec, StringUtf8Coder.of(), StringUtf8Coder.of());

      currentTimerKey = new AtomicReference<>("k0");
      timerTracker =
          new FnApiTimerBundleTracker<>(
              StringUtf8Coder.of(),
              (Coder<BoundedWindow>) (Coder) GlobalWindow.Coder.INSTANCE,
              currentTimerKey::get,
              () -> GlobalWindow.INSTANCE);

      timerKeys = new String[] {"k0", "k1", "k2", "k3"};
      timers = new Timer[16];
      for (int i = 0; i < timers.length; i++) {
        String key = timerKeys[i & 3];
        timers[i] =
            Timer.of(
                key,
                "tag-" + i,
                Collections.singletonList(GlobalWindow.INSTANCE),
                Instant.ofEpochMilli(1000L + (15 - i)),
                Instant.ofEpochMilli(1000L + i),
                PaneInfo.NO_FIRING,
                CausedByDrain.NORMAL);
      }
    }
  }

  @Benchmark
  public ValueState<String> bindValueCacheHit(BenchmarkState state) {
    return state.accessor.bindValue("v1", state.valueSpec, StringUtf8Coder.of());
  }

  @Benchmark
  public BagState<String> bindBagCacheHit(BenchmarkState state) {
    return state.accessor.bindBag("b1", state.bagSpec, StringUtf8Coder.of());
  }

  @Benchmark
  public MapState<String, String> bindMapCacheHit(BenchmarkState state) {
    return state.accessor.bindMap("m1", state.mapSpec, StringUtf8Coder.of(), StringUtf8Coder.of());
  }

  @Benchmark
  public int timerModifiedBatch(BenchmarkState state) {
    for (int i = 0; i < state.timers.length; i++) {
      state.currentTimerKey.set(state.timerKeys[i & 3]);
      state.timerTracker.timerModified("t1", TimeDomain.EVENT_TIME, state.timers[i]);
    }
    int size = state.timerTracker.getBundleModifications().getModifiedEventTimersOrdered().size();
    state.timerTracker.reset();
    return size;
  }
}
