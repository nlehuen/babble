/-
  BabbleFormal.Audit
  Mechanical axiom audit (BIP046-Q6): prints the axiom footprint of every headline theorem
  so `formal/verify.sh` can fail if `sorryAx` or any custom axiom ever appears.
-/
import BabbleFormal

#print axioms BabbleFormal.Capability.mut_shared_never_const_shared
#print axioms BabbleFormal.Capability.const_never_transfers_to_mut
#print axioms BabbleFormal.Capability.adapt_deep_immut_stored_is_deep_immut
#print axioms BabbleFormal.EffectSummary.satisfies_trans
#print axioms BabbleFormal.EffectSummary.callingCompose_monotone_cb
#print axioms BabbleFormal.gfpIter_above_postfixpoint
#print axioms BabbleFormal.evalSync_implies_evalSend
#print axioms BabbleFormal.const_shared_send_is_sync
#print axioms BabbleFormal.parallel_multi_drf
#print axioms BabbleFormal.scoped_borrow_drf_and_unwritten
#print axioms BabbleFormal.disjoint_inplace_drf
#print axioms BabbleFormal.parallel_reduce_chunks_eq_foldl
#print axioms BabbleFormal.protoInv_reachable
#print axioms BabbleFormal.cancel_monotonic_and_no_new_claims
#print axioms BabbleFormal.normal_completion_exact_coverage
#print axioms BabbleFormal.failure_never_silently_succeeds
