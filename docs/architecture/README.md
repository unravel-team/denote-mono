# Architecture review

Open [architecture.html](architecture.html) for the overview.
Open [design.html](design.html) for the detailed design, stored fields, component contracts, tests, and limits.
Both pages contain all four PNGs inline. They need no server or external scripts.

The editable scenes and their previews are:

- `overview.excalidraw` and `overview.png`: system boundaries and ownership.
- `components.excalidraw` and `components.png`: component connections.
- `state.excalidraw` and `state.png`: stored files and invariants.
- `flow.excalidraw` and `flow.png`: ingest work, structural gate, and handoff.

Open an `.excalidraw` scene in the [Excalidraw editor](https://excalidraw.com/) to view or edit it.
Use the editor's export command to save a new PNG.
To update a standalone HTML page, embed the updated PNGs in the page as base64 image data.
The diagram authoring tools are not included.

The diagrams group supporting note bricks for readability.
The detailed design names their source owners and contracts.
The documents describe local code, not a deployed service or proven editorial quality.
