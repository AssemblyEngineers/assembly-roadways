# Marker survey

The fixture places one stone at each marker. The solver reads ownership at the marker
and at its neighbor. The `survey` payload starts with version byte 1, followed by 1 if
the marker wrote its own cell or 0 otherwise. The remaining bytes are the ASCII name
of the neighbor's builder, empty when there is no answer. The unsolved pair first gives
`01 00` for each. After replay, the second marker gives `01 01 66 69 72 73 74` for
the first marker's name. The lowerer checks the version and places the stone.
The forbidden variant reads a clock so the loader can refuse a real violation.
