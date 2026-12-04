# R8 rules for release builds. kotlinx.serialization ships its own consumer rules;
# the codec works on JsonElement trees, so no model classes need keeping.
# Keep line numbers for readable crash traces.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# #428: after Forget or Cancel, TalkBack focus goes back to the secret row through the Compose semantics id of that row.
# Both accessors are Kotlin-internal, so AccessibilityFocus.kt calls them by reflection; R8 must keep their names.
-keep,allowshrinking class androidx.compose.ui.node.DelegatableNodeKt {
    androidx.compose.ui.node.LayoutNode requireLayoutNode(androidx.compose.ui.node.DelegatableNode);
}
-keep,allowshrinking class androidx.compose.ui.node.LayoutNode {
    int getSemanticsId();
    androidx.compose.ui.node.Owner getOwner$ui();
}
