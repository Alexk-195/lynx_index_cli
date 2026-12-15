# lynx_index — Retrieval Eval Set (CGAL, source `cgal`)

Source project: `cgal` (CGAL repo: package headers, examples, and doc/user-manual texts).
Format: see `golden_answers.md`. Several acceptable files are listed in one cell as `a`; `b` (any hit counts).
Authored by sampling real files (see docs/evaluation.md), reading them, and writing the question an agent would ask
plus the keywords it would type; no path hints.

Pairs 28-50 were added in ticket 2691 (seed `2691`, strata headers 12, examples 6, manual texts 5; sampling is documented in `docs/evaluation.md`).

| # | Query | Keywords | Expected path | Note |
|---|-------|----------|---------------|------|
| 1 | Slice a triangle mesh with a plane and get the intersection as polylines | Polygon_mesh_slicer plane polyline slicing mesh | `PMP_Boolean_operations/include/CGAL/Polygon_mesh_slicer.h` | |
| 2 | Mesher that refines a 3D mesh with two levels, one for surface facets and one for tetrahedra | Mesher_3 facets tets mesher level | `Mesh_3/include/CGAL/Mesh_3/Mesher_3.h` | |
| 3 | Mesh sizing field built from an AABB tree of the input surface | Sizing_field_with_aabb_tree sizing field AABB | `Mesh_3/include/CGAL/Sizing_field_with_aabb_tree.h` | |
| 4 | Draw a polyhedron in the basic viewer | draw polyhedron Basic_viewer | `Polyhedron/include/CGAL/draw_polyhedron.h` | |
| 5 | d-dimensional point class in the Kernel_d | Point_d Kernel_d point class | `Kernel_d/include/CGAL/Kernel_d/Point_d.h` | first keywords (Point_d dimension kernel point) missed top-20; retry without the generic words found it |
| 6 | Vertex class of the triangulation data structure that stores a pointer to an incident cell | Triangulation_ds_vertex TDS vertex incident cell | `Triangulation/include/CGAL/Triangulation_ds_vertex.h` | |
| 7 | Default traits class for general polygon set boolean operations on polygons | Gps_default_traits general polygon set traits | `Boolean_set_operations_2/include/CGAL/Boolean_set_operations_2/Gps_default_traits.h` | |
| 8 | Models of quadratic programs built from iterators or from a plain program object | Quadratic_program_from_iterators QP models | `QP_solver/include/CGAL/QP_models.h` | |
| 9 | Reader for DXF files that produces circular arcs and segments | Dxf_reader DXF circular arcs | `Circular_kernel_2/include/CGAL/IO/Dxf_reader.h` | |
| 10 | Point cloud classification feature based on the vertical extent of clusters | Cluster_vertical_extent classification feature cluster | `Classification/include/CGAL/Classification/Feature/Cluster_vertical_extent.h` | |
| 11 | Translation of the Periodic 4 hyperbolic octagon, group element of the hyperbolic translation group | Hyperbolic_octagon_translation periodic hyperbolic | `Periodic_4_hyperbolic_triangulation_2/include/CGAL/Hyperbolic_octagon_translation.h` | |
| 12 | Searching reflex edges of a Nef polyhedron for convex decomposition | Reflex_edge_searcher convex decomposition Nef reflex | `Convex_decomposition_3/include/CGAL/Convex_decomposition_3/Reflex_edge_searcher.h` | |
| 13 | Face base class for constrained Delaunay triangulations that stores which edges are constrained | Constrained_Delaunay_triangulation_face_base_2 constrained face base | `Triangulation_2/include/CGAL/Constrained_Delaunay_triangulation_face_base_2.h` | |
| 14 | Header that checks the commercial license macro of the Polygon Mesh Processing locate component | POLYGON_MESH_PROCESSING_LOCATE_COMMERCIAL_LICENSE license locate | `Installation/include/CGAL/license/Polygon_mesh_processing/locate.h` | generated license check |
| 15 | Adapter that exposes a 2D kernel interface on top of the dimension-generic NewKernel_d | Kernel_2_interface NewKernel_d | `NewKernel_d/include/CGAL/NewKernel_d/Kernel_2_interface.h` | |
| 16 | Plane map explorer for Nef polyhedra in 2D | PM_explorer Nef_2 plane map explorer | `Nef_2/include/CGAL/Nef_2/PM_explorer.h` | |
| 17 | Config macros for the 3D mesh generation package such as verbose flag and intrusive list optimizations | CGAL_MESH_3_VERBOSE Mesh_3 config intrusive list | `Mesh_3/include/CGAL/Mesh_3/config.h` | |
| 18 | Predicate comparing a spherical kernel object to the right in the circular kernel 3 | compare_to_right spherical kernel Circular_kernel_3 | `Circular_kernel_3/include/CGAL/Circular_kernel_3/internal_function_compare_to_right_spherical_kernel.h` | |
| 19 | Example of how to build an arrangement that keeps the history of the curves that created each edge | Arr_with_hist arrangement curve history insert | `Arrangement_on_surface_2/examples/Arrangement_on_surface_2/curve_history.cpp` | |
| 20 | Example for remeshing a surface with approximated centroidal Voronoi diagram clustering | acvd remeshing clusters PMP | `PMP_Remeshing/examples/PMP_Remeshing/acvd_remeshing_example.cpp` | |
| 21 | Example comparing several 2D scattered data interpolation methods on a Delaunay triangulation | interpolation_2 Interpolation_traits_2 natural neighbor Delaunay | `Interpolation/examples/Interpolation/interpolation_2.cpp` | |
| 22 | Example that fills holes in a polygon mesh by triangulating and refining the hole | hole filling triangulate refine holes mesh | `PMP_Mesh_repair/examples/PMP_Mesh_repair/hole_filling_example_SM.cpp`; `PMP_Mesh_repair/examples/PMP_Mesh_repair/hole_filling_example_OM.cpp` | Surface_mesh and OpenMesh variants of the same example |
| 23 | Example reading PLY points with colors and intensity into a tuple property map | read_ply_points colors intensity property map PLY | `Point_set_processing_3/examples/Point_set_processing_3/read_ply_points_with_colors_example.cpp` | |
| 24 | Example that wraps mixed inputs (triangle soup, segment soup and point set) in one alpha wrap | alpha wrap mixed inputs triangle soup segment soup point set | `Alpha_wrap_3/examples/Alpha_wrap_3/mixed_inputs_wrap.cpp` | |
| 25 | User manual chapter on computing intersections of curves with a sweep line | surface sweep intersection curves sweep line | `Surface_sweep_2/doc/Surface_sweep_2/Surface_sweep_2.txt` | |
| 26 | Manual chapter on envelopes of surfaces in 3D and xy-monotone surfaces | envelope xy-monotone surfaces lower upper envelope | `Envelope_3/doc/Envelope_3/Envelope_3.txt` | |
| 27 | Package description of the 2D polygon partitioning package for monotone and convex decomposition | polygon partitioning monotone convex | `Partition_2/doc/Partition_2/PackageDescription.txt` | first keywords (Partition_2 polygon partition monotone convex) missed top-20; retry with the manual's wording found it |
| 28 | Delaunay triangulation face base that caches the circumcenter of each face | Delaunay_triangulation_face_base_with_circumcenter_2 circumcenter invalidate_circumcenter | `Triangulation_2/include/CGAL/Delaunay_triangulation_face_base_with_circumcenter_2.h` | |
| 29 | Timer class to measure elapsed user process time with start, stop and precision | Timer start stop elapsed precision | `Profiling_tools/include/CGAL/Timer.h` | |
| 30 | Helper structs of the d-dimensional triangulation such as dark full cell data and a comparator of faces with a common first vertex | Dark_full_cell_data Compare_faces_with_common_first_vertex Triangulation internal | `Triangulation/include/CGAL/Triangulation/internal/utilities.h` | |
| 31 | Remove isolated vertices and tiny connected components from a polygon mesh | remove_isolated_vertices remove_connected_components_of_negligible_size repair mesh | `PMP_Mesh_repair/include/CGAL/Polygon_mesh_processing/repair.h` | |
| 32 | Qt graphics item that draws a regular grid with horizontal and vertical spacing | RegularGridGraphicsItem boundingRect paint verticesPen | `GraphicsView/include/CGAL/Qt/RegularGridGraphicsItem.h` | |
| 33 | Test whether two polygons or polygons with holes intersect | do_intersect Polygon_2 Polygon_with_holes_2 s_do_intersect | `Boolean_set_operations_2/include/CGAL/Boolean_set_operations_2/do_intersect.h` | |
| 34 | Topology traits for arrangements embedded on a sphere with identified poles | Arr_spherical_topology_traits_2 Dcel Geometry_traits_2 sphere | `Arrangement_on_surface_2/include/CGAL/Arr_spherical_topology_traits_2.h` | |
| 35 | Algebraic extension traits for the square root extension number type | Algebraic_extension_traits Sqrt_extension Standardise | `Number_types/include/CGAL/Sqrt_extension/Algebraic_extension_traits.h` | |
| 36 | Filtered predicate that first evaluates an approximate predicate and falls back to the exact one | Filtered_predicate2 Approximate_predicate Exact_predicate To_exact_converter | `NewKernel_d/include/CGAL/NewKernel_d/Filtered_predicate2.h` | |
| 37 | Writer for polygon meshes in the VRML 2.0 file format | File_writer_VRML_2 VRML write_header facets | `Stream_support/include/CGAL/IO/VRML/File_writer_VRML_2.h` | |
| 38 | Sphere map half loop of a Nef polyhedron with twin, incident sphere face and facet | SHalfloop_base twin incident_sface Sphere_circle | `Nef_3/include/CGAL/Nef_3/SHalfloop.h` | |
| 39 | Compute the determinant of small matrices from 2x2 up to 5x5 | determinant a00 a01 RT matrix | `Kernel_23/include/CGAL/determinant.h` | |
| 40 | Autorefine a triangle soup read from a file and write the result | autorefine_triangle_soup read_polygon_soup repair_polygon_soup | `PMP_Boolean_operations/examples/PMP_Boolean_operations/soup_autorefinement.cpp` | |
| 41 | Add an extra handle to a vertex base class of a 2D triangulation | Triangulation_vertex_base_2 set_associated_vertex Vertex_handle Rebind_TDS | `Triangulation_2/examples/Triangulation_2/adding_handles.cpp` | |
| 42 | Read a PLY file into a point set and list its properties such as an integer label | Point_set_3 read_PLY property_map label write_PLY | `Point_set_3/examples/Point_set_3/point_set_read_ply.cpp` | |
| 43 | Apollonius graph with filtered traits that does not store hidden sites, insert then remove all sites | Apollonius_graph_filtered_traits_2 Apollonius_graph_vertex_base_2 hidden sites | `Apollonius_graph_2/examples/Apollonius_graph_2/ag2_filtered_traits_no_hidden.cpp` | |
| 44 | Reconstruct a curve from weighted 2D points with optimal transportation and list isolated vertices and edges | Optimal_transportation_reconstruction_2 mass property map list_output run | `Optimal_transportation_reconstruction_2/examples/Optimal_transportation_reconstruction_2/otr2_mass_example.cpp` | |
| 45 | Compare algebraic real numbers like sqrt(2) and sqrt(3) and get a value between two roots with the algebraic kernel | Algebraic_kernel_d_1 Compare_1 Bound_between_1 construct_algebraic_real_1 | `Algebraic_kernel_d/examples/Algebraic_kernel_d/Compare_1.cpp` | |
| 46 | User manual of the basic viewer package with the draw function and Graphics_scene options | Basic_viewer Graphics_scene draw Graphics_scene_options Qt | `Basic_viewer/doc/Basic_viewer/Basic_viewer.txt` | |
| 47 | Scale-space surface reconstruction from an unordered point set into a triangulated surface mesh | scale space surface reconstruction point set | `Scale_space_reconstruction_3/doc/Scale_space_reconstruction_3/Scale_space_reconstruction_3.txt` | |
| 48 | Package description of Surface Mesh Topology for curves on a combinatorial surface | Surface Mesh Topology PolygonalSchema WeightFunctor curves | `Surface_mesh_topology/doc/Surface_mesh_topology/PackageDescription.txt` | |
| 49 | Package description of the 2D circular geometry kernel with circles, circular arcs and line segments | Circular Kernel 2D circular arcs CircularKernel | `Circular_kernel_2/doc/Circular_kernel_2/PackageDescription.txt` | |
| 50 | Package description for Delaunay triangulations on the 2-sphere | triangulation on sphere Delaunay 2-sphere PackageDescription | `Triangulation_on_sphere_2/doc/Triangulation_on_sphere_2/PackageDescription.txt` | |
