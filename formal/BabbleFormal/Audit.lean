/-
  BabbleFormal.Audit
  Exhaustive Lean 4 kernel declaration & axiom audit (`BIP046`):
    1. Prints `#print axioms` for every headline theorem across the `BabbleFormal` modules.
    2. Walks EVERY constant in the `BabbleFormal` namespace inside the compiled Lean kernel
       `Environment` (`SMap.fold` over imported and local constants), rejecting any unsafe
       declaration or any transitive dependency on an axiom outside
       `{propext, Quot.sound, Classical.choice}` (catching `sorryAx`, `Lean.ofReduceBool`,
       `Lean.trustCompiler`, or custom postulates on any helper or theorem).
-/
import Lean
import BabbleFormal

-- 1. Capability.lean
#print axioms BabbleFormal.Capability.mut_shared_never_const_shared
#print axioms BabbleFormal.Capability.const_never_transfers_to_mut
#print axioms BabbleFormal.Capability.resolve_stored_only_shared
#print axioms BabbleFormal.Capability.stored_always_adapts
#print axioms BabbleFormal.Capability.view_implies_implicitTransfer
#print axioms BabbleFormal.Capability.adapt_deep_immut_stored_is_deep_immut
#print axioms BabbleFormal.Capability.adaptPath_const_never_mut
#print axioms BabbleFormal.Capability.adaptPath_deep_immut_stored_preserves

-- 2. Effect.lean
#print axioms BabbleFormal.EffectSummary.normalize_idem
#print axioms BabbleFormal.EffectSummary.receiverSatisfies_iff_contravariant_transfer
#print axioms BabbleFormal.no_common_nonunique_receiver_for_constShared_and_mutBorrowed
#print axioms BabbleFormal.EffectSummary.satisfies_trans
#print axioms BabbleFormal.EffectSummary.intersect_sub_left
#print axioms BabbleFormal.EffectSummary.callingCompose_monotone_cb

-- 3. ModalKind.lean
#print axioms BabbleFormal.gfpIter_above_postfixpoint
#print axioms BabbleFormal.evalSync_implies_evalSend
#print axioms BabbleFormal.const_shared_send_is_sync
#print axioms BabbleFormal.javaAxiom_mut_send_nonsync_rejected
#print axioms BabbleFormal.naive_unconditional_dfs_cache_corrupts
#print axioms BabbleFormal.dfsNode_guarded_sound
#print axioms BabbleFormal.dfsNode_guarded_top_sound

-- 4. ParallelDRF.lean
#print axioms BabbleFormal.evalPath_frame_sound
#print axioms BabbleFormal.evalParExpr_frame_sound
#print axioms BabbleFormal.evalParExpr_preserves_heapKind
#print axioms BabbleFormal.branchMutPool_disjoint_sibling_readPool
#print axioms BabbleFormal.checked_parallel_operational_drf
#print axioms BabbleFormal.parallel_multi_drf
#print axioms BabbleFormal.scoped_borrow_operational_unmodified
#print axioms BabbleFormal.scoped_borrow_drf_and_unwritten
#print axioms BabbleFormal.disjoint_inplace_operational_drf
#print axioms BabbleFormal.disjoint_inplace_drf
#print axioms BabbleFormal.constBorrowed_adaptPath_never_mut
#print axioms BabbleFormal.constBorrowed_writeField_rejected
#print axioms BabbleFormal.constBorrowed_no_escape
#print axioms BabbleFormal.scoped_const_borrow_full_lifecycle_drf
#print axioms BabbleFormal.scoped_borrow_without_disjointness_races
#print axioms BabbleFormal.scoped_borrow_if_escaped_races_post_join
#print axioms BabbleFormal.scoped_borrow_with_unconfined_global_races
#print axioms BabbleFormal.shallow_unique_without_deep_unique_races
#print axioms BabbleFormal.arbitrary_tree_reduce_eq_foldl
#print axioms BabbleFormal.stridedPartition_disjoint
#print axioms BabbleFormal.arrayPartition_disjoint
#print axioms BabbleFormal.steppedAxis_injective
#print axioms BabbleFormal.two_tree_topologies_agree
#print axioms BabbleFormal.parallel_reduce_chunks_eq_foldl

-- 5. ParallelProtocol.lean
#print axioms BabbleFormal.protoInv_reachable
#print axioms BabbleFormal.no_premature_termination
#print axioms BabbleFormal.normal_completion_exact_coverage
#print axioms BabbleFormal.failure_never_silently_succeeds
#print axioms BabbleFormal.firstError_cas_immutable
#print axioms BabbleFormal.cancel_monotonic_and_bounded_claims
#print axioms BabbleFormal.nonatomic_post_cancel_claim_witness

-- 6. Core (Babble Core reference interpreter, BIP046-I3)
#print axioms BabbleFormal.Core.wrap_inRange
#print axioms BabbleFormal.Core.wrap_of_inRange
#print axioms BabbleFormal.Core.wrap_add_wrap_left
#print axioms BabbleFormal.Core.wrap_mul_wrap_left
#print axioms BabbleFormal.Core.Int'.add_assoc
#print axioms BabbleFormal.Core.Int'.mul_assoc
#print axioms BabbleFormal.Core.Int'.mul_add
#print axioms BabbleFormal.Core.Int'.sub_eq_add_neg
#print axioms BabbleFormal.Core.Int'.bitNot_bitNot
#print axioms BabbleFormal.Core.Int'.shl_one
#print axioms BabbleFormal.Core.Int'.fdiv_fmod_reconstruct
#print axioms BabbleFormal.Core.Int'.floorMod_pos_range
#print axioms BabbleFormal.Core.Int'.floorDiv_min_neg_one

-- 7. Featherweight (Featherweight Babble type safety and capabilities, BIP046-I3)
#print axioms BabbleFormal.Featherweight.binOp_sigK
#print axioms BabbleFormal.Featherweight.tc_sound
#print axioms BabbleFormal.Featherweight.BinOp.apply_typed
#print axioms BabbleFormal.Featherweight.HasType.substTop
#print axioms BabbleFormal.Featherweight.progress
#print axioms BabbleFormal.Featherweight.preservation
#print axioms BabbleFormal.Featherweight.preservation_steps
#print axioms BabbleFormal.Featherweight.type_safety
#print axioms BabbleFormal.Featherweight.stuck_int_app
#print axioms BabbleFormal.Featherweight.counter_safe
#print axioms BabbleFormal.Featherweight.Frozen.reaches
#print axioms BabbleFormal.Featherweight.deep_immutability_invariant
#print axioms BabbleFormal.Featherweight.Steps.frozen_unchanged
#print axioms BabbleFormal.Featherweight.Steps.deep_immutability
#print axioms BabbleFormal.Featherweight.deep_immutability
#print axioms BabbleFormal.Featherweight.write_through_const_rejected
#print axioms BabbleFormal.Featherweight.freeze_over_mut_rejected
#print axioms BabbleFormal.Featherweight.HasType.le
#print axioms BabbleFormal.Featherweight.HasType.ofNone
#print axioms BabbleFormal.Featherweight.Step.freezes_sub
#print axioms BabbleFormal.Featherweight.borrowed_read_typed
#print axioms BabbleFormal.Featherweight.write_through_borrowed_rejected
#print axioms BabbleFormal.Featherweight.const_closure_typed
#print axioms BabbleFormal.Featherweight.const_closure_over_cell_rejected
#print axioms BabbleFormal.Featherweight.mut_closure_over_cell_typed
#print axioms BabbleFormal.Featherweight.freezeBox_typed
#print axioms BabbleFormal.Featherweight.freezeBox_runs
#print axioms BabbleFormal.Featherweight.freezeBox_frozen
#print axioms BabbleFormal.Featherweight.unique_outside_freeze_rejected
#print axioms BabbleFormal.Featherweight.unique_in_cell_rejected
#print axioms BabbleFormal.Featherweight.write_to_frozen_rejected
#print axioms BabbleFormal.Featherweight.Run.frame_prop
#print axioms BabbleFormal.Featherweight.Runs.frame
#print axioms BabbleFormal.Featherweight.heap_frame_non_interference
#print axioms BabbleFormal.Featherweight.const_closure_non_interference
#print axioms BabbleFormal.Featherweight.bumper_writes
#print axioms BabbleFormal.Featherweight.bumper_non_interference
#print axioms BabbleFormal.Featherweight.Ty.Le.trans
#print axioms BabbleFormal.Featherweight.no_heap_pollution
#print axioms BabbleFormal.Featherweight.cell_never_polluted
#print axioms BabbleFormal.Featherweight.covariant_reads_typed
#print axioms BabbleFormal.Featherweight.covariant_write_rejected
#print axioms BabbleFormal.Featherweight.ECtx.inv
#print axioms BabbleFormal.Featherweight.freeze_preservation
#print axioms BabbleFormal.Featherweight.run_preservation
#print axioms BabbleFormal.Featherweight.run_progress
#print axioms BabbleFormal.Featherweight.preservation_runs
#print axioms BabbleFormal.Featherweight.Run.frozen_unchanged
#print axioms BabbleFormal.Featherweight.Runs.frozen_unchanged
#print axioms BabbleFormal.Featherweight.freeze_sound
#print axioms BabbleFormal.Featherweight.realFreeze_typed
#print axioms BabbleFormal.Featherweight.realFreeze_runs
#print axioms BabbleFormal.Featherweight.realFreeze_frozen
#print axioms BabbleFormal.Featherweight.aliasedFreeze_typed
#print axioms BabbleFormal.Featherweight.aliasedFreeze_throws
#print axioms BabbleFormal.Featherweight.heldFreeze_throws
#print axioms BabbleFormal.Featherweight.freeze_cell_holder_rejected
#print axioms BabbleFormal.Featherweight.step_sound
#print axioms BabbleFormal.Featherweight.step_complete
#print axioms BabbleFormal.Featherweight.step_iff
#print axioms BabbleFormal.Featherweight.Step.deterministic
#print axioms BabbleFormal.Featherweight.eval_sound
#print axioms BabbleFormal.Featherweight.counter_evaluates
#print axioms BabbleFormal.Featherweight.bumper_evaluates
#print axioms BabbleFormal.Featherweight.counter_runs

-- 8. RewriteRules (Algebraic/bitwise laws, odd-mul injectivity, AlgebraicVerifier.Sign, BIP046-I2)
#print axioms BabbleFormal.RewriteRules.floorDiv_floorMod_reconstruct_wrap
#print axioms BabbleFormal.RewriteRules.floorDiv_one
#print axioms BabbleFormal.RewriteRules.floorDiv_neg_one
#print axioms BabbleFormal.RewriteRules.floorMod_one
#print axioms BabbleFormal.RewriteRules.floorMod_neg_one
#print axioms BabbleFormal.RewriteRules.floorDiv_zero
#print axioms BabbleFormal.RewriteRules.floorMod_zero
#print axioms BabbleFormal.RewriteRules.floorDiv_self
#print axioms BabbleFormal.RewriteRules.floorMod_self
#print axioms BabbleFormal.RewriteRules.floorMod_idem
#print axioms BabbleFormal.RewriteRules.floorDiv_mul_cancel_no_overflow
#print axioms BabbleFormal.RewriteRules.neg_neg_of_inRange
#print axioms BabbleFormal.RewriteRules.sub_add_cancel
#print axioms BabbleFormal.RewriteRules.add_sub_cancel_right
#print axioms BabbleFormal.RewriteRules.add_sub_cancel_left
#print axioms BabbleFormal.RewriteRules.sub_sub_self_left
#print axioms BabbleFormal.RewriteRules.add_const_gather
#print axioms BabbleFormal.RewriteRules.mul_const_gather
#print axioms BabbleFormal.RewriteRules.wabs_neg
#print axioms BabbleFormal.RewriteRules.mul_odd_injective
#print axioms BabbleFormal.RewriteRules.even_mul_not_injective
#print axioms BabbleFormal.RewriteRules.Sign.join_comm
#print axioms BabbleFormal.RewriteRules.Sign.join_idem
#print axioms BabbleFormal.RewriteRules.Sign.join_sound_left
#print axioms BabbleFormal.RewriteRules.Sign.join_sound_right
#print axioms BabbleFormal.RewriteRules.Sign.negate_sound
#print axioms BabbleFormal.RewriteRules.Sign.add_sound
#print axioms BabbleFormal.RewriteRules.Sign.comp_inc_sound
#print axioms BabbleFormal.RewriteRules.ImpreciseEquiv.of_terminating
#print axioms BabbleFormal.RewriteRules.ImpreciseEquiv.trans
#print axioms BabbleFormal.RewriteRules.imprecise_refl
#print axioms BabbleFormal.RewriteRules.imprecise_comm
#print axioms BabbleFormal.RewriteRules.assoc_exact
#print axioms BabbleFormal.RewriteRules.imprecise_congr
#print axioms BabbleFormal.RewriteRules.drop_not_imprecise
#print axioms BabbleFormal.RewriteRules.speculate_not_imprecise
#print axioms BabbleFormal.RewriteRules.diverging_swap_not_imprecise

-- 9. PipelineRules (BIP042 R1-R8 stream/range rewrites and cost model monotonicity, BIP046-I2)
#print axioms BabbleFormal.PipelineRules.r1_map_fusion
#print axioms BabbleFormal.PipelineRules.r1_flatMap_map
#print axioms BabbleFormal.PipelineRules.r2_filter_fusion
#print axioms BabbleFormal.PipelineRules.r2_filter_split
#print axioms BabbleFormal.PipelineRules.r3_filter_reorder
#print axioms BabbleFormal.PipelineRules.r4_map_filter_pushdown
#print axioms BabbleFormal.PipelineRules.r4a_map_filter_independent
#print axioms BabbleFormal.PipelineRules.strict_mono_lt_iff
#print axioms BabbleFormal.PipelineRules.strict_mono_le_iff
#print axioms BabbleFormal.PipelineRules.injective_eq_iff
#print axioms BabbleFormal.PipelineRules.r4b_map_filter_strict_mono_lt
#print axioms BabbleFormal.PipelineRules.r4b_map_filter_injective_eq
#print axioms BabbleFormal.PipelineRules.r5_injective_distinct_pushdown
#print axioms BabbleFormal.PipelineRules.r6_clamp_incl_le
#print axioms BabbleFormal.PipelineRules.r6_clamp_incl_lt
#print axioms BabbleFormal.PipelineRules.r6_clamp_excl_lt
#print axioms BabbleFormal.PipelineRules.r6_clamp_incl_ge
#print axioms BabbleFormal.PipelineRules.r6_clamp_incl_gt
#print axioms BabbleFormal.PipelineRules.r7_monotone_takeWhile_asc_le
#print axioms BabbleFormal.PipelineRules.r7_monotone_takeWhile_asc_lt
#print axioms BabbleFormal.PipelineRules.r7_monotone_takeWhile_desc_ge
#print axioms BabbleFormal.PipelineRules.r7_monotone_guardRange_incl_ge
#print axioms BabbleFormal.PipelineRules.r8_associative_tree_reduce
#print axioms BabbleFormal.PipelineRules.satAdd_mono
#print axioms BabbleFormal.PipelineRules.satMul2_mono
#print axioms BabbleFormal.PipelineRules.pipe_filter_cost_mono
#print axioms BabbleFormal.PipelineRules.r1_materialize_strict_cost
#print axioms BabbleFormal.PipelineRules.r2_fusion_cost_le
#print axioms BabbleFormal.PipelineRules.fusion_imprecise
#print axioms BabbleFormal.PipelineRules.map_filter_fusion_imprecise
#print axioms BabbleFormal.PipelineRules.take_fusion_not_imprecise

-- 10. SymbolicEffect (higher-order effect summaries, BIP046-I1)
#print axioms BabbleFormal.Symbolic.instantiate_mono
#print axioms BabbleFormal.Symbolic.instantiate_le_iff
#print axioms BabbleFormal.Symbolic.instantiate_sound
#print axioms BabbleFormal.Symbolic.instantiate_pure

-- 11. CallContract (slot modes, callback sinks and return recipes, BIP046-I1)
#print axioms BabbleFormal.SlotMode.join_assoc
#print axioms BabbleFormal.SlotMode.join_comm
#print axioms BabbleFormal.SlotMode.join_idem
#print axioms BabbleFormal.SlotMode.le_unknown
#print axioms BabbleFormal.SlotMode.ownAfter_mono
#print axioms BabbleFormal.SlotMode.dispatch_sound
#print axioms BabbleFormal.Sink.join_assoc
#print axioms BabbleFormal.Recipe.join_assoc
#print axioms BabbleFormal.Recipe.join_mentions

-- 12. AliasHeap (static freeze check, BIP046-I1)
#print axioms BabbleFormal.AliasHeap.isDeeplyUnique_ok
#print axioms BabbleFormal.AliasHeap.notBorrowed_disjoint
#print axioms BabbleFormal.AliasHeap.static_implies_deeplyUnique
#print axioms BabbleFormal.AliasHeap.static_freeze_sound
#print axioms BabbleFormal.AliasHeap.AHeap.le_join_left
#print axioms BabbleFormal.AliasHeap.AHeap.join_least
#print axioms BabbleFormal.AliasHeap.havoc_describes
#print axioms BabbleFormal.AliasHeap.havoc_demotes

-- 13. TypeVariance (covariance of generic types, BIP046-I1)
#print axioms BabbleFormal.TypeVariance.subst_sub
#print axioms BabbleFormal.TypeVariance.member_sound
#print axioms BabbleFormal.TypeVariance.writable_sound
#print axioms BabbleFormal.TypeVariance.mutable_invariant
#print axioms BabbleFormal.TypeVariance.covariant_consistent

-- 14. TypeAlgebra (core subtyping, packs, narrowing, BIP046-I1)
#print axioms BabbleFormal.TypeAlgebra.Sub.trans
#print axioms BabbleFormal.TypeAlgebra.Sub.sound
#print axioms BabbleFormal.TypeAlgebra.Sub.antisymm
#print axioms BabbleFormal.TypeAlgebra.den_expand
#print axioms BabbleFormal.TypeAlgebra.pack_solution
#print axioms BabbleFormal.TypeAlgebra.subtract_sound
#print axioms BabbleFormal.TypeAlgebra.exhaustive
#print axioms BabbleFormal.TypeAlgebra.narrow_sound
#print axioms BabbleFormal.TypeAlgebra.join_bounds

-- Exhaustive kernel environment scan across all `BabbleFormal.*` constants:
open Lean Elab Command in
#eval show CommandElabM Unit from do
  let env ← getEnv
  let allowed : List Name := [``propext, ``Quot.sound, ``Classical.choice]
  let babbleDecls : Array (Name × ConstantInfo) :=
    env.constants.fold (init := #[]) fun acc declName cinfo =>
      if (`BabbleFormal).isPrefixOf declName && !declName.isInternalDetail then
        acc.push (declName, cinfo)
      else
        acc
  if babbleDecls.isEmpty then
    throwError "kernel audit found zero BabbleFormal declarations"
  for (declName, cinfo) in babbleDecls do
    if cinfo.isUnsafe then
      throwError m!"forbidden non-safe declaration in BabbleFormal: {declName}"
    let axs ← liftTermElabM (Lean.collectAxioms declName)
    for ax in axs do
      if !allowed.contains ax then
        throwError m!"non-standard kernel postulate {ax} used by {declName}"
  IO.println s!"KERNEL_AXIOM_AUDIT_OK: {babbleDecls.size} BabbleFormal kernel declarations audited"
