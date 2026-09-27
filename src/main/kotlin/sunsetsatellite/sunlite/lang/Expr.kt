package sunsetsatellite.sunlite.lang

abstract class Expr : Element {
    data class Binary(val left: Expr, val operator: Token, val right: Expr) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitBinaryExpr(this)
        }

        override fun getLine(): Int {
            return operator.line
        }

        override fun getFile(): String? {
            return operator.file
        }

        override fun getExprType(): Type {
            if (operator.type == TokenType.STAR || operator.type == TokenType.SLASH || operator.type == TokenType.MINUS) {
                if (left.getExprType() == Type.DOUBLE || right.getExprType() == Type.DOUBLE) {
                    return Type.DOUBLE
                } else if (left.getExprType() == Type.FLOAT || right.getExprType() == Type.FLOAT) {
                    return Type.FLOAT
                } else if (left.getExprType() == Type.LONG || right.getExprType() == Type.LONG) {
                    return Type.LONG
                } else if (left.getExprType() == Type.INT || right.getExprType() == Type.INT) {
                    return Type.INT
                } else if (left.getExprType() == Type.SHORT || right.getExprType() == Type.SHORT) {
                    return Type.SHORT
                }
                return Type.BYTE
            }
            if (operator.type != TokenType.PLUS) {
                return Type.BOOLEAN
            } else {
                if (left.getExprType() == Type.DOUBLE || right.getExprType() == Type.DOUBLE) {
                    return Type.DOUBLE
                } else if (left.getExprType() == Type.FLOAT || right.getExprType() == Type.FLOAT) {
                    return Type.FLOAT
                } else if (left.getExprType() == Type.LONG || right.getExprType() == Type.LONG) {
                    return Type.LONG
                } else if (left.getExprType() == Type.INT || right.getExprType() == Type.INT) {
                    return Type.INT
                } else if (left.getExprType() == Type.SHORT || right.getExprType() == Type.SHORT) {
                    return Type.SHORT
                } else if (left.getExprType() == Type.BYTE || right.getExprType() == Type.BYTE) {
                    return Type.BYTE
                }
                return Type.STRING
            }
        }
    }

    data class Grouping(val expression: Expr) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitGroupingExpr(this)
        }

        override fun getLine(): Int {
            return expression.getLine()
        }

        override fun getFile(): String? {
            return expression.getFile()
        }

        override fun getExprType(): Type {
            return expression.getExprType()
        }
    }

    data class Unary(val operator: Token, val right: Expr) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitUnaryExpr(this)
        }

        override fun getLine(): Int {
            return operator.line
        }

        override fun getFile(): String? {
            return operator.file
        }

        override fun getExprType(): Type {
            if (operator.type == TokenType.BANG) {
                return Type.BOOLEAN
            } else if (operator.type == TokenType.MINUS) {
                return right.getExprType()
            } else if(operator.type == TokenType.PLUS_PLUS || operator.type == TokenType.MINUS_MINUS) {
                return right.getExprType()
            }
            return Type.UNKNOWN
        }
    }

    data class Literal(val value: Any?, val lineNumber: Int, val currentFile: String?, val type: Type = Type.UNKNOWN) :
        Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitLiteralExpr(this)
        }

        override fun getLine(): Int {
            return lineNumber
        }

        override fun getFile(): String? {
            return currentFile
        }

        override fun getExprType(): Type {
            return type
        }
    }

    data class Variable(val name: Token, val type: Type = Type.UNKNOWN, val constant: Boolean = false) : Expr(),
        NamedExpr {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitVariableExpr(this)
        }

        override fun getLine(): Int {
            return name.line
        }

        override fun getFile(): String? {
            return name.file
        }

        override fun getNameToken(): Token {
            return name
        }

        override fun getExprType(): Type {
            return type
        }
    }

    /*class GenericVariable(name: Token, val typeParameters: List<Param>): Variable(name) {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitVariableExpr(this)
        }

        override fun getLine(): Int {
            return name.line
        }

        override fun getFile(): String? {
            return name.file
        }

        override fun getNameToken(): Token {
            return name
        }
    }*/

    data class Assign(val name: Token, val value: Expr, val operator: TokenType, val type: Type) : Expr(), NamedExpr {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitAssignExpr(this)
        }

        override fun getLine(): Int {
            return name.line
        }

        override fun getFile(): String? {
            return name.file
        }

        override fun getNameToken(): Token {
            return name
        }

        override fun getExprType(): Type {
            return type
        }

    }

    data class Logical(val left: Expr, val operator: Token, val right: Expr) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitLogicalExpr(this)
        }

        override fun getLine(): Int {
            return operator.line
        }

        override fun getFile(): String? {
            return operator.file
        }

        override fun getExprType(): Type {
            return Type.BOOLEAN
        }
    }

    data class Call(val callee: Expr, val paren: Token, val arguments: List<Expr>, val typeArgs: List<Param>,
                    var safe: Boolean = false
    ) : Expr(), GenericExpr {

        init {
            safe = if(callee is Get){
                callee.safe
            } else {
                if(callee is Call){
                    callee.safe
                } else {
                    false
                }
            }
        }

        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitCallExpr(this)
        }

        override fun getLine(): Int {
            return paren.line
        }

        override fun getFile(): String? {
            return paren.file
        }

        override fun getExprType(): Type {
            val type = callee.getExprType()
            if (type is Type.Reference) {
                if (type.type == PrimitiveType.CLASS) {
                    if (!typeArgs.isEmpty()) {
                        val rawType = type.returnType
                        return Type.ofGenericObject(rawType.getName(), typeArgs)
                    }
                    return type.returnType
                } else {
                    val reified = Type.reify(type, typeArgs) as Type.Reference
                    val reifiedReturnType = reified.returnType
                    return reifiedReturnType
                }
                /*if(type.type == PrimitiveType.FUNCTION){
                    if (!typeArgs.isEmpty()) {
                        return Type.reify(type, typeArgs)
                    }
                }*/
            }
            return Type.UNKNOWN
        }

        override fun getTypeArguments(): List<Param> {
            return typeArgs
        }
    }

    data class Lambda(val function: Stmt.Function) : Expr(), NamedExpr {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitLambdaExpr(this)
        }

        override fun getLine(): Int {
            return function.name.line
        }

        override fun getFile(): String? {
            return function.getFile()
        }

        override fun getNameToken(): Token {
            return function.name
        }

        override fun getExprType(): Type {
            return Type.ofFunction(function.name.lexeme, function.returnType, function.params)
        }
    }

    data class Get(
        val obj: Expr, val name: Token, val type: Type = Type.UNKNOWN, val constant: Boolean = false, val safe: Boolean = false,
        var typeParams: List<Param> =
            if (obj.getExprType() is Type.Reference) {
                val ref = obj.getExprType() as Type.Reference
                if (ref.type == PrimitiveType.OBJECT) {
                    ref.typeParams
                } else {
                    listOf()
                }
            } else {
                listOf()
            }
    ) : Expr(), NamedExpr, GenericExpr {


        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitGetExpr(this)
        }

        override fun getLine(): Int {
            return name.line
        }

        override fun getFile(): String? {
            return name.file
        }

        override fun getNameToken(): Token {
            return name
        }

        override fun getExprType(): Type {
            return type
        }

        override fun getTypeArguments(): List<Param> {
            return typeParams
        }
    }

    data class ArrayGet(val obj: Expr, val what: Expr, val token: Token) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitArrayGetExpr(this)
        }

        override fun getLine(): Int {
            return token.line
        }

        override fun getFile(): String? {
            return token.file
        }

        override fun getExprType(): Type {
            if (obj.getExprType() is Type.Reference) {
                val ref = obj.getExprType() as Type.Reference
                when (ref.type) {
                    PrimitiveType.TABLE, PrimitiveType.ARRAY -> {
                        return ref.returnType
                    }
                    PrimitiveType.TUPLE -> {
                        return ref.typeParams[((what as Literal).value as Number).toInt()].type
                    }
                    else -> {}
                }
            }
            if(obj.getExprType() == Type.STRING){
                return Type.STRING
            }
            return Type.UNKNOWN
        }
    }

    data class Set(
        val obj: Expr,
        val name: Token,
        val value: Expr,
        val operator: TokenType,
        val type: Type = Type.UNKNOWN
    ) : Expr(), NamedExpr {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitSetExpr(this)
        }

        override fun getLine(): Int {
            return name.line
        }

        override fun getFile(): String? {
            return name.file
        }

        override fun getNameToken(): Token {
            return name
        }

        override fun getExprType(): Type {
            return type
        }

    }

    data class ArraySet(
        val obj: Expr,
        val what: Expr,
        val value: Expr,
        val token: Token,
        val operator: TokenType,
        val type: Type = Type.UNKNOWN
    ) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitArraySetExpr(this)
        }

        override fun getLine(): Int {
            return token.line
        }

        override fun getFile(): String? {
            return token.file
        }

        override fun getExprType(): Type {
            return type
        }
    }

    data class MultiSet(
        val objs: List<Expr>,
        val collection: Expr,
        val token: Token,
        val type: Type = Type.UNKNOWN
    ) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitMultiSetExpr(this)
        }

        override fun getExprType(): Type {
           return type
        }

        override fun getLine(): Int {
            return token.line
        }

        override fun getFile(): String? {
            return token.file
        }

    }

    data class This(val keyword: Token, val type: Type = Type.UNKNOWN) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitThisExpr(this)
        }

        override fun getLine(): Int {
            return keyword.line
        }

        override fun getFile(): String? {
            return keyword.file
        }

        override fun getExprType(): Type {
            return type
        }
    }

    data class Super(val keyword: Token, var method: Token, val type: Type = Type.UNKNOWN) : Expr(), NamedExpr {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitSuperExpr(this)
        }

        override fun getLine(): Int {
            return keyword.line
        }

        override fun getFile(): String? {
            return keyword.file
        }

        override fun getNameToken(): Token {
            return method
        }

        override fun getExprType(): Type {
            return type
        }
    }

    data class Check(val left: Expr, val operator: Token, val right: Type) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitCheckExpr(this)
        }

        override fun getLine(): Int {
            return operator.line
        }

        override fun getFile(): String? {
            return operator.file
        }

        override fun getExprType(): Type {
            return Type.BOOLEAN
        }
    }

    data class Cast(val left: Expr, val operator: Token, val right: Type) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitCastExpr(this)
        }

        override fun getLine(): Int {
            return operator.line
        }

        override fun getFile(): String? {
            return operator.file
        }

        override fun getExprType(): Type {
            return right
        }
    }

    data class Array(val expr: List<Expr>, val bracket: Token, val type: Type) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitArrayExpr(this)
        }

        override fun getExprType(): Type {
            return type
        }

        override fun getLine(): Int {
            return bracket.line
        }

        override fun getFile(): String? {
            return bracket.file
        }
    }

    data class Tuple(val exprs: List<Expr>, val paren: Token) : Expr() {
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitTupleExpr(this)
        }

        override fun getExprType(): Type {
            return Type.ofTuple(exprs.map { it.getExprType() })
        }

        override fun getLine(): Int {
            return paren.line
        }

        override fun getFile(): String? {
            return paren.file
        }
    }

    data class If(val condition: Expr, val thenBranch: Expr, val elseBranch: Expr, val type: Type): Expr(){
        override fun <R> accept(visitor: Visitor<R>): R? {
            return visitor.visitIfExpr(this)
        }

        override fun getExprType(): Type {
            return type
        }

        override fun getLine(): Int {
            return condition.getLine()
        }

        override fun getFile(): String? {
            return condition.getFile()
        }

    }

    interface Visitor<R> {
        fun visitBinaryExpr(expr: Binary): R
        fun visitGroupingExpr(expr: Grouping): R
        fun visitUnaryExpr(expr: Unary): R
        fun visitLiteralExpr(expr: Literal): R
        fun visitVariableExpr(expr: Variable): R
        fun visitAssignExpr(expr: Assign): R
        fun visitLogicalExpr(expr: Logical): R
        fun visitCallExpr(expr: Call): R?
        fun visitLambdaExpr(expr: Lambda): R
        fun visitGetExpr(expr: Get): R
        fun visitArrayGetExpr(expr: ArrayGet): R
        fun visitArraySetExpr(expr: ArraySet): R
        fun visitSetExpr(expr: Set): R
        fun visitThisExpr(expr: This): R
        fun visitSuperExpr(expr: Super): R
        fun visitCheckExpr(expr: Check): R
        fun visitCastExpr(expr: Cast): R
        fun visitArrayExpr(expr: Array): R
        fun visitIfExpr(expr: If): R
        fun visitTupleExpr(expr: Tuple): R
        fun visitMultiSetExpr(expr: MultiSet): R
    }

    interface NamedExpr : Element {
        fun getNameToken(): Token
    }

    interface GenericExpr : Element {
        fun getTypeArguments(): List<Param>
    }

    abstract fun <R> accept(visitor: Visitor<R>): R?
    abstract fun getExprType(): Type
}