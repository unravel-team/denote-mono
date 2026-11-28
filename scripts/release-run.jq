# A successful run of another workflow, fork, or commit is not release proof.
(.id | tostring) == $run and .repository.full_name == $repo and
.head_repository.full_name == $repo and .head_sha == $sha and
.path == ".github/workflows/release.yml" and .event == "workflow_dispatch" and
.status == "completed" and .conclusion == "success"
