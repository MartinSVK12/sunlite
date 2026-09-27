package sunsetsatellite.sunlite.lang

import sunsetsatellite.sunlite.vm.NativesContainer
import sunsetsatellite.sunlite.vm.SLNativeFuncObj

class TypeCollector(val sunlite: Sunlite, val natives: NativesContainer) : Stmt.Visitor<Unit>, Expr.Visitor<Unit> {

    var currentClass: Stmt.Class? = null
    var currentScopeCandidate: Scope? = null
    var currentId: Int = -1

    val typeHierarchy: MutableMap<String, TypePrototype> = mutableMapOf()
    var typeScopes: MutableList<Scope> = mutableListOf()
    var path: String? = null
    var currentScope: Scope? = Scope(Token.identifier("<global>", -1, "<global>"), mutableMapOf(), id = currentId)


    abstract class ElementPrototype(val id: Int) {
        abstract fun getElementType(): Type
        abstract fun isConstant(): Boolean
    }

    inner class VariablePrototype(val type: Type, val constant: Boolean, id: Int) : ElementPrototype(id) {
        override fun toString(): String {
            return ": $type"
        }

        override fun getElementType(): Type {
            return type
        }

        override fun isConstant(): Boolean {
            return constant
        }
    }

    inner class FunctionPrototype(
        val name: Token,
        val modifier: Array<FunctionModifier>,
        val params: List<Param>,
        val returnType: Type,
        val typeParams: List<Param> = listOf(),
        id: Int
    ) : ElementPrototype(id) {
        override fun toString(): String {
            return "${name.lexeme}(${params.map { "${it.token.lexeme}: ${it.type}" }.joinToString()}): $returnType"
        }

        override fun getElementType(): Type {
            if (typeParams.isNotEmpty()) {
                return Type.ofGenericFunction(name.lexeme, returnType, params, typeParams)
            }
            return Type.ofFunction(name.lexeme, returnType, params)
        }

        override fun isConstant(): Boolean {
            return true
        }
    }

    class Scope(
        val name: Token,
        val contents: MutableMap<Token, ElementPrototype>,
        val depth: Int = -1,
        var outer: Scope? = null,
        var inner: MutableList<Scope> = mutableListOf(),
        var representing: ElementPrototype? = null,
        val id: Int
    ) {
        override fun toString(): String {
            return "scope '${name.lexeme}'"
        }
    }

    data class TypePrototype(
        val name: String,
        val superclass: String,
        val superinterfaces: List<String>,
        val typeParameters: List<String>,
        val modifier: ClassModifier,
        val scope: Scope?,
        val incomplete: Boolean = false,
        val isInterface: Boolean = false,
        val id: Int
    )

    init {
        reset()
    }

    fun reset() {
        typeScopes.clear()
        currentScope = Scope(Token.identifier("<global>", -1, "<global>"), mutableMapOf(), id = currentId)
        typeScopes.add(currentScope!!)
        natives.getNatives().filter { it.value is SLNativeFuncObj }.forEach {
            addFunction(
                Token.identifier(it.key, -1, "<global>"),
                arrayOf(FunctionModifier.NATIVE),
                listOf(),
                (it.value as SLNativeFuncObj).value.returnType
            )
        }
    }

    fun addVariable(name: Token, type: Type, constant: Boolean = false): VariablePrototype {
        if (currentScope?.contents?.mapKeys { it.key.lexeme }?.containsKey(name.lexeme) == true) {
            if(currentScope?.contents?.get(name)?.id == currentId){
                sunlite.error(
                    name,
                    "Variable '${name.lexeme}' already declared in this scope."
                )
            }
        }
        val v = VariablePrototype(type, constant, currentId)
        currentScope?.contents?.put(name, v)
        return v
    }

    fun addFunction(
        name: Token,
        modifier: Array<FunctionModifier>,
        params: List<Param>,
        returnType: Type,
        typeParams: List<Param> = listOf()
    ) {
        if (currentScope?.outer?.equals(typeScopes[0]) == true && typeScopes[0].contents.mapKeys { it.key.lexeme }.containsKey(name.lexeme)) {
            sunlite.error(
                name,
                "Cannot overwrite global function '${name.lexeme}'."
            )
        }
        if (currentScope?.contents?.mapKeys { it.key.lexeme }?.containsKey(name.lexeme) == true) {
            if(currentScope?.contents?.get(name)?.id == currentId){
                sunlite.error(
                    name,
                    "Function '${name.lexeme}' already declared in this scope."
                )
            }
        }
        currentScope?.contents?.put(name, FunctionPrototype(name, modifier, params, returnType, typeParams, currentId))
    }

    fun addScope(name: Token, representing: ElementPrototype? = null) {
        if (currentScope == null) {
            currentScope = Scope(name, mutableMapOf(), representing = representing, id = currentId)
            typeScopes = typeScopes.filter { it.name.lexeme != currentScope!!.name.lexeme }.toMutableList()
            typeScopes.add(currentScope!!)
        } else {
            if(currentScope!!.inner.firstOrNull { it.name.lexeme == name.lexeme } != null){
                currentScope = currentScope!!.inner.first { it.name.lexeme == name.lexeme }
                return
            }
            val scope = Scope(name, mutableMapOf(), currentScope!!.depth + 1, representing = representing, id = currentId)
            currentScope!!.inner = currentScope!!.inner.filter { it.name.lexeme != name.lexeme }.toMutableList()
            currentScope!!.inner.add(scope)
            scope.outer = currentScope
            currentScope = scope
        }
    }

    fun removeScope() {
        currentScope = currentScope?.outer
    }

    fun collect(statements: List<Stmt>, path: String? = null, id: Int) {
        this.path = path
        this.currentId = id
        addScope(Token.identifier(path.toString(), -1, path))
        statements.forEach { it.accept(this) }
        removeScope()
    }

    fun getValidScope(
        scope: Scope?,
        name: Token,
        enclosing: Token? = null,
        offset: Int = 0,
        enclosingScope: Scope? = null
    ): Scope? {
        var enclosingS: Scope? = enclosingScope
        if (scope == null) return null
        if (scope.name.lexeme == enclosing?.lexeme) {
            enclosingS = scope
        }
        if (scope.contents.keys.map { it.lexeme }.contains(name.lexeme)) {
            currentScopeCandidate = scope
        }
        if (enclosingS != null && scope.depth <= enclosingS.depth + offset && scope.contents.keys.map { it.lexeme }
                .contains(name.lexeme)) {
            return scope
        } else {
            var valid: Scope? = null
            scope.inner.forEach {
                valid = getValidScope(it, name, enclosing, offset, enclosingS)
                if (valid != null) return valid
            }
            return valid
        }
    }

    fun findType(name: Token, enclosing: Token? = null, offset: Int = 0): ElementPrototype? {
        currentScopeCandidate = null
        val globalScope = typeScopes[0]
        if (globalScope.contents.keys.map { it.lexeme }.contains(name.lexeme)) {
            return globalScope.contents.mapKeys { it.key.lexeme }[name.lexeme]
        }
        val scope = getValidScope(typeScopes.firstOrNull(), name, enclosing, offset)
        if (scope == null && currentScopeCandidate == null) return null
        if (currentScopeCandidate != null) return currentScopeCandidate!!.contents.mapKeys { it.key.lexeme }[name.lexeme]
        return scope?.contents?.mapKeys { it.key.lexeme }[name.lexeme]
    }

    fun findProp(name: Token, enclosing: Token? = null, offset: Int = 0, beginningScope: Scope? = null): Pair<Scope?,ElementPrototype?>? {
        currentScopeCandidate = null
        val globalScope = typeScopes[0]
        if (globalScope.contents.keys.map { it.lexeme }.contains(name.lexeme)) {
            return globalScope to globalScope.contents.mapKeys { it.key.lexeme }[name.lexeme]
        }
        val scope = getValidScope(beginningScope ?: typeScopes.firstOrNull(), name, enclosing, offset)
        if (scope == null && currentScopeCandidate == null) return null
        if (currentScopeCandidate != null) return currentScopeCandidate to currentScopeCandidate!!.contents.mapKeys { it.key.lexeme }[name.lexeme]
        return scope to scope?.contents?.mapKeys { it.key.lexeme }[name.lexeme]
    }

    override fun visitExprStmt(stmt: Stmt.Expression) {
        stmt.expr.accept(this)
    }

    override fun visitPrintStmt(stmt: Stmt.Print) {
        // nothing to collect
    }

    override fun visitVarStmt(stmt: Stmt.Var) {
        addVariable(
            stmt.name,
            stmt.type,
            stmt.modifier == FieldModifier.CONST || stmt.modifier == FieldModifier.STATIC_CONST
        )
        stmt.initializer?.accept(this)
    }

    override fun visitBlockStmt(stmt: Stmt.Block) {
        addScope(Token.identifier("<block>", stmt.lineNumber, stmt.currentFile))
        stmt.statements.forEach { it.accept(this) }
        removeScope()
    }

    override fun visitIfStmt(stmt: Stmt.If) {
        stmt.condition.accept(this)
        stmt.thenBranch.accept(this)
        stmt.elseBranch?.accept(this)
    }

    override fun visitWhileStmt(stmt: Stmt.While) {
        stmt.condition.accept(this)
        stmt.body.accept(this)
    }

    override fun visitBreakStmt(stmt: Stmt.Break) {
        // nothing to collect
    }

    override fun visitContinueStmt(stmt: Stmt.Continue) {
        // nothing to collect
    }

    override fun visitFunctionStmt(stmt: Stmt.Function) {
        val typeParams = stmt.typeParameters.toMutableList()
        currentClass?.typeParameters?.forEach { typeParams.add(it) }
        addFunction(stmt.name, stmt.modifier, stmt.params, stmt.returnType, typeParams)
        addScope(stmt.name)
        stmt.params.forEach { addVariable(it.token, it.type) }
        stmt.body.forEach { it.accept(this) }
        removeScope()
    }

    override fun visitReturnStmt(stmt: Stmt.Return) {
        stmt.value?.accept(this)
    }

    override fun visitClassStmt(stmt: Stmt.Class) {
        val classParams = stmt.typeParameters
        val v = addVariable(stmt.name, Type.ofClass(stmt.name.lexeme, classParams))
        addScope(stmt.name, v)
        currentClass = stmt
        val superclass = stmt.superclass?.name?.lexeme ?: "<nil>"
        val superinterfaces = stmt.superinterfaces.map { it.name.lexeme }.toMutableList()
        if (typeHierarchy.containsKey(stmt.name.lexeme) && !typeHierarchy[stmt.name.lexeme]?.incomplete!! && typeHierarchy[stmt.name.lexeme]?.id == currentId) {
            sunlite.error(
                stmt.name,
                "Class '${stmt.name.lexeme}' already defined."
            )
        }
        typeHierarchy[stmt.name.lexeme] =
            TypePrototype(
                stmt.name.lexeme,
                superclass,
                superinterfaces,
                stmt.typeParameters.map { it.token.lexeme },
                stmt.modifier,
                currentScope!!,
	            incomplete = false,
	            isInterface = false,
	            id = currentId
            )
        stmt.superclass?.let {
            addVariable(Token.identifier("<superclass>", it.getLine(), it.getFile()), Type.ofClass(it.name.lexeme))
        }
        stmt.superinterfaces.forEach {
            addVariable(
                Token.identifier("<superinterface ${it.name.lexeme}>", it.getLine(), it.getFile()),
                Type.ofClass(it.name.lexeme)
            )
        }
        stmt.fieldDefaults.forEach { it.accept(this) }
        stmt.methods.forEach { it.accept(this) }
        stmt.typeParameters.forEach {
            addVariable(
                Token.identifier(
                    "<${it.token.lexeme}>",
                    it.token.line,
                    it.token.file
                ), it.type
            )
        }
        currentClass = null
        removeScope()
    }

    override fun visitInterfaceStmt(stmt: Stmt.Interface) {
        addVariable(stmt.name, Type.ofClass(stmt.name.lexeme))
        val superinterfaces = stmt.superinterfaces.map { it.name.lexeme }.toMutableList()
        if (typeHierarchy.containsKey(stmt.name.lexeme) && !typeHierarchy[stmt.name.lexeme]?.incomplete!! && typeHierarchy[stmt.name.lexeme]?.id == currentId) {
            sunlite.error(
                stmt.name,
                "Interface '${stmt.name.lexeme}' already defined."
            )
        }
        addScope(stmt.name)
        typeHierarchy[stmt.name.lexeme] =
            TypePrototype(
                stmt.name.lexeme,
                "<nil>",
                superinterfaces,
                stmt.typeParameters.map { it.token.lexeme },
                ClassModifier.ABSTRACT,
                currentScope!!,
                incomplete = false,
	            isInterface = true,
	            id = currentId
            )
        stmt.methods.forEach { it.accept(this) }
        stmt.superinterfaces.forEach {
            addVariable(
                Token.identifier("<superinterface ${it.name.lexeme}>", it.getLine(), it.getFile()),
                Type.ofClass(it.name.lexeme)
            )
        }
        stmt.typeParameters.forEach {
            addVariable(
                Token.identifier(
                    "<${it.token.lexeme}>",
                    it.token.line,
                    it.token.file
                ), it.type
            )
        }
        removeScope()
    }

    override fun visitIncludeStmt(stmt: Stmt.Include) {
        // nothing to collect
    }

    override fun visitImportStmt(stmt: Stmt.Import) {
        // nothing to collect
    }

    override fun visitModuleStmt(stmt: Stmt.Module) {
        addScope(Token.identifier("<module ${stmt.path.lexeme}>", stmt.keyword))
        stmt.stmts.forEach { it.accept(this) }
        removeScope()
    }

    override fun visitTryCatchStmt(stmt: Stmt.TryCatch) {
        addScope(Token.identifier("<try ${stmt.tryToken.hashCode()}>", stmt.catchToken))
        stmt.tryBody.accept(this)
        removeScope()
        addScope(Token.identifier("<catch ${stmt.catchToken.hashCode()}>", stmt.catchToken))
        addVariable(stmt.catchVariable.token, stmt.catchVariable.type, true)
        stmt.catchBody.accept(this)
        removeScope()
    }

    override fun visitThrowStmt(stmt: Stmt.Throw) {
        stmt.expr.accept(this)
    }

    override fun visitAnnotationStmt(stmt: Stmt.Annotation) {

    }

    override fun visitSuperInitStmt(stmt: Stmt.SuperInit) {
        stmt.expr.accept(this)
    }

    override fun visitBinaryExpr(expr: Expr.Binary) {
        expr.left.accept(this)
        expr.right.accept(this)
    }

    override fun visitGroupingExpr(expr: Expr.Grouping) {
        expr.expression.accept(this)
    }

    override fun visitUnaryExpr(expr: Expr.Unary) {
        expr.right.accept(this)
    }

    override fun visitLiteralExpr(expr: Expr.Literal) {

    }

    override fun visitVariableExpr(expr: Expr.Variable) {

    }

    override fun visitAssignExpr(expr: Expr.Assign) {
        expr.value.accept(this)
    }

    override fun visitLogicalExpr(expr: Expr.Logical) {
        expr.left.accept(this)
        expr.right.accept(this)
    }

    override fun visitCallExpr(expr: Expr.Call) {
        expr.callee.accept(this)
        expr.arguments.forEach { it.accept(this) }
    }

    override fun visitLambdaExpr(expr: Expr.Lambda) {
        expr.function.accept(this)
    }

    override fun visitGetExpr(expr: Expr.Get) {
        expr.obj.accept(this)
    }

    override fun visitArrayGetExpr(expr: Expr.ArrayGet) {
        expr.obj.accept(this)
        expr.what.accept(this)
    }

    override fun visitArraySetExpr(expr: Expr.ArraySet) {
        expr.obj.accept(this)
        expr.what.accept(this)
        expr.value.accept(this)
    }

    override fun visitSetExpr(expr: Expr.Set) {
        expr.obj.accept(this)
        expr.value.accept(this)
    }

    override fun visitThisExpr(expr: Expr.This) {

    }

    override fun visitSuperExpr(expr: Expr.Super) {

    }

    override fun visitCheckExpr(expr: Expr.Check) {
        expr.left.accept(this)
    }

    override fun visitCastExpr(expr: Expr.Cast) {
        expr.left.accept(this)
    }

    override fun visitArrayExpr(expr: Expr.Array) {
        expr.expr.forEach { it.accept(this) }
    }

    override fun visitIfExpr(expr: Expr.If) {
        expr.condition.accept(this)
        expr.thenBranch.accept(this)
        expr.elseBranch.accept(this)
    }

    override fun visitTupleExpr(expr: Expr.Tuple) {
        expr.exprs.forEach { it.accept(this) }
    }

    override fun visitMultiSetExpr(expr: Expr.MultiSet) {
        expr.objs.forEach { it.accept(this) }
        expr.collection.accept(this)
    }

}